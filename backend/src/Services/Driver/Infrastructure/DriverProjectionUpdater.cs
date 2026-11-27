using Driver.Domain;
using StackExchange.Redis;

namespace Driver.Infrastructure;

/// <summary>
/// Narrow projection outcome. Redis failure degrades discovery only;
/// it never becomes a Driver-domain failure.
/// </summary>
public enum ProjectionResult
{
    Applied,
    IgnoredAsStale,
    RejectedNotAvailable,
    Degraded,
}

public sealed record ProjectionOutcome(ProjectionResult Result, string Reason);

/// <summary>
/// Redis connection/namespace options for the derived Driver projection.
/// B-owned keys only (<see cref="RedisProjectionFunction.MetaKeyPrefix"/> /
/// <see cref="RedisProjectionFunction.CandidatesGeoKey"/>); no other
/// service's namespace is touched. Defaults match compose (service `redis`).
/// </summary>
public sealed class DriverProjectionRedisOptions
{
    public string Host { get; init; } =
        Environment.GetEnvironmentVariable("REDIS_HOST") ?? "redis";

    public int Port { get; init; } =
        int.TryParse(Environment.GetEnvironmentVariable("REDIS_PORT"), out var p) ? p : 6379;
}

/// <summary>
/// Production boundary for the derived availability/location projection
/// (B-W04-06). Owns: input validation, FUNCTION LOAD lifecycle, FCALL
/// invocation, result mapping, failure mapping.
///
/// Authority rule: the caller's <see cref="DriverStatus"/> +
/// aggregateVersion + <see cref="LocationSample"/> are inputs; this updater
/// never generates Driver versions and never mutates domain state. A Redis
/// outage returns Degraded — the authoritative Driver semantics are
/// unaffected and the projection can be rebuilt later from authority.
/// A timeout is NOT proof the write did not happen (remote-call rule);
/// Degraded honestly represents that uncertainty.
/// </summary>
public sealed class DriverProjectionUpdater
{
    private readonly IConnectionMultiplexer _mux;
    private readonly DriverProjectionRedisOptions _options;

    public DriverProjectionUpdater(
        IConnectionMultiplexer mux,
        DriverProjectionRedisOptions options)
    {
        _mux = mux ?? throw new ArgumentNullException(nameof(mux));
        _options = options ?? throw new ArgumentNullException(nameof(options));
    }

    /// <summary>
    /// Ensures the expected function library is present. Safe/idempotent:
    /// a present library is never replaced (an unexpected incompatible
    /// library fails safe at call time instead of being overwritten).
    /// Returns true when this call loaded the library.
    /// </summary>
    public async Task<bool> EnsureFunctionAsync(CancellationToken ct = default)
    {
        var db = _mux.GetDatabase();
        RedisResult list;
        try
        {
            list = await db.ExecuteAsync("FUNCTION", "LIST",
                "LIBRARYNAME", RedisProjectionFunction.LibraryName).ConfigureAwait(false);
        }
        catch (RedisException ex)
        {
            throw new InvalidOperationException(
                "Redis projection function lookup failed.", ex);
        }

        if (IsLibraryPresent(list))
            return false;

        try
        {
            await db.ExecuteAsync("FUNCTION", "LOAD",
                RedisProjectionFunction.LibrarySource).ConfigureAwait(false);
        }
        catch (RedisServerException ex) when (
            ex.Message.Contains("already exists", StringComparison.OrdinalIgnoreCase))
        {
            // Lost a race with another loader holding the same library name.
            return false;
        }

        return true;
    }

    public async Task<bool> EnsureStatusLocationFunctionAsync(CancellationToken ct = default)
    {
        var db = _mux.GetDatabase();
        RedisResult list;
        try
        {
            list = await db.ExecuteAsync("FUNCTION", "LIST",
                "LIBRARYNAME", RedisProjectionFunction.StatusLocationLibraryName).ConfigureAwait(false);
        }
        catch (RedisException ex)
        {
            throw new InvalidOperationException(
                "Redis status/location projection function lookup failed.", ex);
        }

        if (IsLibraryPresent(list))
            return false;

        try
        {
            await db.ExecuteAsync("FUNCTION", "LOAD",
                RedisProjectionFunction.StatusLocationLibrarySource).ConfigureAwait(false);
        }
        catch (RedisServerException ex) when (
            ex.Message.Contains("already exists", StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        return true;
    }

    public async Task<ProjectionOutcome> UpdateAsync(
        string driverId,
        DriverStatus status,
        int aggregateVersion,
        LocationSample location,
        CancellationToken ct = default,
        long sessionEpoch = 0)
    {
        if (string.IsNullOrWhiteSpace(driverId))
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:driverId");
        if (aggregateVersion < 0)
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:version");
        if (location.CapturedAt == default)
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:capturedAt");
        if (!LocationValidator.IsValid(location))
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:location");

        var db = _mux.GetDatabase();
        var metaKey = (RedisKey)RedisProjectionFunction.MetaKey(driverId);
        var geoKey = (RedisKey)RedisProjectionFunction.CandidatesGeoKey;
        var args = new RedisValue[]
        {
            aggregateVersion.ToString(System.Globalization.CultureInfo.InvariantCulture),
            ToDerivedStatus(status),
            location.CapturedAt.ToUniversalTime().ToString("o", System.Globalization.CultureInfo.InvariantCulture),
            location.DeviceSessionId,
            location.SequenceNo.ToString(System.Globalization.CultureInfo.InvariantCulture),
            location.MessageId,
            location.Lat.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
            location.Lon.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
            driverId,
            sessionEpoch.ToString(System.Globalization.CultureInfo.InvariantCulture),
        };

        try
        {
            ct.ThrowIfCancellationRequested();
            var result = await CallAsync(db, RedisProjectionFunction.FunctionName, metaKey, geoKey, args).ConfigureAwait(false);
            return MapResult((int)result);
        }
        catch (RedisServerException ex) when (IsMissingFunction(ex))
        {
            // Bounded recovery: the library may be absent after a fresh
            // Redis (re)start. Load once and retry once — never a loop, and
            // never a blind REPLACE of a present-but-foreign library.
            try
            {
                await EnsureFunctionAsync(ct).ConfigureAwait(false);
                var result = await CallAsync(db, RedisProjectionFunction.FunctionName, metaKey, geoKey, args).ConfigureAwait(false);
                return MapResult((int)result);
            }
            catch (Exception retry) when (retry is RedisException or OperationCanceledException or InvalidOperationException)
            {
                return DegradedFor(retry);
            }
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException)
        {
            return DegradedFor(ex);
        }
    }

    /// <summary>
    /// Atomically projects a committed authoritative status/version without
    /// coordinates. OFFLINE/RESERVED/ON_TRIP remove GEO membership; AVAILABLE
    /// also remains out of GEO until a later fresh location command at this
    /// exact version is accepted. Redis does not mint or infer a version.
    /// </summary>
    public async Task<ProjectionOutcome> UpdateStatusAsync(
        string driverId,
        DriverStatus status,
        int aggregateVersion,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId))
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:driverId");
        if (aggregateVersion < 0)
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:version");

        var db = _mux.GetDatabase();
        var args = new RedisValue[]
        {
            aggregateVersion.ToString(System.Globalization.CultureInfo.InvariantCulture),
            ToDerivedStatus(status),
            driverId,
        };
        try
        {
            ct.ThrowIfCancellationRequested();
            var result = await CallAsync(
                db,
                RedisProjectionFunction.StatusFunctionName,
                RedisProjectionFunction.MetaKey(driverId),
                RedisProjectionFunction.CandidatesGeoKey,
                args).ConfigureAwait(false);
            return MapResult((int)result);
        }
        catch (RedisServerException ex) when (IsMissingFunction(ex))
        {
            try
            {
                await EnsureFunctionAsync(ct).ConfigureAwait(false);
                var result = await CallAsync(
                    db,
                    RedisProjectionFunction.StatusFunctionName,
                    RedisProjectionFunction.MetaKey(driverId),
                    RedisProjectionFunction.CandidatesGeoKey,
                    args).ConfigureAwait(false);
                return MapResult((int)result);
            }
            catch (Exception retry) when (retry is RedisException or OperationCanceledException or InvalidOperationException)
            {
                return DegradedFor(retry);
            }
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException)
        {
            return DegradedFor(ex);
        }
    }

    /// <summary>
    /// Applies a committed status/version and, only for AVAILABLE, restores
    /// GEO membership at the Driver's last authoritative position. The stored
    /// capturedAt is deliberately left unchanged, so Matching still excludes
    /// positions older than its freshness threshold. Used by release and
    /// completion transitions; an equal-version replay repairs missing GEO.
    /// </summary>
    public async Task<ProjectionOutcome> UpdateStatusWithLocationAsync(
        string driverId,
        DriverStatus status,
        int aggregateVersion,
        double latitude,
        double longitude,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId))
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:driverId");
        if (aggregateVersion < 0)
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:version");
        if (!double.IsFinite(latitude) || !double.IsFinite(longitude) ||
            latitude is < -90 or > 90 || longitude is < -180 or > 180)
            return new ProjectionOutcome(ProjectionResult.Degraded, "degraded:invalid-input:location");

        var db = _mux.GetDatabase();
        var args = new RedisValue[]
        {
            aggregateVersion.ToString(System.Globalization.CultureInfo.InvariantCulture),
            ToDerivedStatus(status),
            driverId,
            latitude.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
            longitude.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
        };
        try
        {
            ct.ThrowIfCancellationRequested();
            var result = await CallAsync(
                db,
                RedisProjectionFunction.StatusLocationFunctionName,
                RedisProjectionFunction.MetaKey(driverId),
                RedisProjectionFunction.CandidatesGeoKey,
                args).ConfigureAwait(false);
            return MapResult((int)result);
        }
        catch (RedisServerException ex) when (IsMissingFunction(ex))
        {
            try
            {
                await EnsureStatusLocationFunctionAsync(ct).ConfigureAwait(false);
                var result = await CallAsync(
                    db,
                    RedisProjectionFunction.StatusLocationFunctionName,
                    RedisProjectionFunction.MetaKey(driverId),
                    RedisProjectionFunction.CandidatesGeoKey,
                    args).ConfigureAwait(false);
                return MapResult((int)result);
            }
            catch (Exception retry) when (retry is RedisException or OperationCanceledException or InvalidOperationException)
            {
                return DegradedFor(retry);
            }
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException)
        {
            return DegradedFor(ex);
        }
    }

    // A post-commit recovery fence removes old-session discovery eligibility.
    // Repeated/delayed publication is monotonic and never downgrades an epoch.
    public async Task<ProjectionOutcome> FenceSessionAsync(string driverId, long epoch, CancellationToken ct = default)
    {
        try
        {
            ct.ThrowIfCancellationRequested();
            await EnsureFunctionAsync(ct).ConfigureAwait(false);
            var result = await CallAsync(_mux.GetDatabase(), RedisProjectionFunction.SessionFunctionName,
                RedisProjectionFunction.MetaKey(driverId), RedisProjectionFunction.CandidatesGeoKey,
                [epoch.ToString(System.Globalization.CultureInfo.InvariantCulture), driverId]).ConfigureAwait(false);
            return MapResult((int)result);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException or InvalidOperationException)
        {
            return DegradedFor(ex);
        }
    }

    private static Task<RedisResult> CallAsync(
        IDatabase db, string functionName, RedisKey metaKey, RedisKey geoKey, RedisValue[] args)
    {
        var flat = new object[] { functionName, 2, (string)metaKey!, (string)geoKey! }
            .Concat(args.Select(v => (object)(string)v!))
            .ToArray();
        return db.ExecuteAsync("FCALL", flat);
    }

    private static ProjectionOutcome MapResult(int code) => code switch
    {
        RedisProjectionFunction.Applied =>
            new ProjectionOutcome(ProjectionResult.Applied, "applied"),
        RedisProjectionFunction.MetadataAppliedGeoSkipped =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:geo-skipped-not-indexable-or-stale-position"),
        RedisProjectionFunction.IgnoredAsStale =>
            new ProjectionOutcome(ProjectionResult.IgnoredAsStale, "ignored-as-stale"),
        RedisProjectionFunction.RejectedNotAvailable =>
            new ProjectionOutcome(ProjectionResult.RejectedNotAvailable, "rejected:not-available"),
        RedisProjectionFunction.DegradedWrongType =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:wrong-type-key"),
        RedisProjectionFunction.DegradedBadArguments =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:bad-arguments"),
        RedisProjectionFunction.DegradedCorruptMetadata =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:corrupt-metadata"),
        RedisProjectionFunction.DegradedLegacyAuthorityDomain =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:legacy-projection-domain"),
        _ => new ProjectionOutcome(ProjectionResult.Degraded, $"degraded:unknown-code:{code}"),
    };

    private static ProjectionOutcome DegradedFor(Exception ex) => ex switch
    {
        OperationCanceledException =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:cancelled"),
        RedisConnectionException or RedisTimeoutException =>
            new ProjectionOutcome(ProjectionResult.Degraded, "degraded:redis-unavailable"),
        _ => new ProjectionOutcome(ProjectionResult.Degraded, "degraded:redis-error"),
    };

    private static bool IsMissingFunction(RedisServerException ex) =>
        ex.Message.Contains("NOSCRIPT", StringComparison.OrdinalIgnoreCase)
        || (ex.Message.Contains("function", StringComparison.OrdinalIgnoreCase)
            && (ex.Message.Contains("not found", StringComparison.OrdinalIgnoreCase)
                || ex.Message.Contains("no matching", StringComparison.OrdinalIgnoreCase)));

    private static bool IsLibraryPresent(RedisResult list)
    {
        // FUNCTION LIST LIBRARYNAME <name> returns [] when absent, else one
        // entry per library. RESP shape varies (map vs flat array); walk the
        // whole structure so both shapes match.
        return ContainsText(list, RedisProjectionFunction.LibraryName);
    }

    private static bool ContainsText(RedisResult node, string text)
    {
        if (node.IsNull)
            return false;
        try
        {
            var items = (RedisResult[])node!;
            foreach (var item in items)
            {
                if (ContainsText(item, text))
                    return true;
            }

            return false;
        }
        catch (InvalidCastException)
        {
            // Leaf scalar, not an aggregate.
        }

        try
        {
            return ((string?)node)?.Contains(text, StringComparison.Ordinal) == true;
        }
        catch (InvalidCastException)
        {
            return false;
        }
    }

    private static string ToDerivedStatus(DriverStatus status) => status switch
    {
        DriverStatus.Available => "AVAILABLE",
        DriverStatus.Offline => "OFFLINE",
        DriverStatus.Reserved => "RESERVED",
        DriverStatus.OnTrip => "ON_TRIP",
        _ => throw new ArgumentOutOfRangeException(nameof(status), status, "Unknown DriverStatus."),
    };
}
