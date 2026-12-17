using RideHailing.Observability;
using System.Diagnostics;
using System.Globalization;
using Matching.Application;
using Matching.Domain;
using StackExchange.Redis;

namespace Matching.Infrastructure;

/// <summary>
/// Discovery outcome. A Redis failure is <see cref="DependencyUnavailable"/>, never an empty
/// candidate set or NO_DRIVER. A scan that hits its hard limit before exhausting the radius is
/// <see cref="Incomplete"/>: truncated candidates, never complete absence.
/// </summary>
public abstract record DiscoveryOutcome
{
    public sealed record Discovered(
        IReadOnlyList<RawCandidate> Candidates,
        int CorruptExcluded,
        TimeSpan QueryDuration) : DiscoveryOutcome;

    /// <summary>
    /// The scan bound (<see cref="MatchingPolicy.MaxDiscoveryScan"/>) was reached before radius
    /// exhaustion. Carries the truncated candidates and row count; never interpret it as
    /// NO_DRIVER or as exhaustive.
    /// </summary>
    public sealed record Incomplete(
        IReadOnlyList<RawCandidate> Candidates,
        int CorruptExcluded,
        TimeSpan QueryDuration,
        int ScannedMembers) : DiscoveryOutcome;

    public sealed record DependencyUnavailable(string Reason) : DiscoveryOutcome;
}

/// <summary>
/// Redis GEO candidate discovery: a bounded closest-first GEOSEARCH over the Driver projection,
/// then batched metadata reads. Advisory only: the GEO search and the HGETALL reads are not one
/// atomic snapshot, and Driver authority revalidates at reservation. Unparsable members are
/// dropped, never fabricated.
///
/// One GEOSEARCH with COUNT = MaxDiscoveryScan (never ANY, so results stay closest-first
/// deterministic) bounds the rows; metadata is one HGETALL per row in fixed-size batches. Fewer
/// rows than requested means the radius is exhausted; exactly the requested count means more
/// members may exist (Incomplete, never NO_DRIVER). Redis may still traverse radius matches
/// server-side to pick the closest.
///
/// Key and field names copy the Driver projection contract (driver:candidates,
/// driver:projection:{id}, derivedStatus, aggregateVersion, capturedAt) without referencing the
/// Driver assembly.
/// </summary>
public sealed class CandidateDiscoveryAdapter : ICandidateDiscoverySource
{
    public const string CandidatesGeoKey = "driver:candidates";

    /// <summary>Maximum simultaneous metadata reads per computation.</summary>
    public const int MetadataBatchSize = 50;

    private readonly IConnectionMultiplexer _mux;

    public CandidateDiscoveryAdapter(IConnectionMultiplexer mux)
    {
        _mux = mux ?? throw new ArgumentNullException(nameof(mux));
    }

    public static string MetaKey(string driverId) => $"driver:projection:{driverId}";

    /// <summary>
    /// Discovers raw candidates near the given point. Caller cancellation propagates as
    /// <see cref="OperationCanceledException"/>; a dependency timeout surfaces as
    /// <see cref="DiscoveryOutcome.DependencyUnavailable"/>.
    /// </summary>
    public async Task<DiscoveryOutcome> DiscoverAsync(
        double latitude,
        double longitude,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc,
        CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(policy);
        ValidatePickup(latitude, longitude);
        policy.ThrowIfInvalid();
        if (evaluatedAtUtc == default)
            throw new ArgumentException("An explicit evaluation instant is required.", nameof(evaluatedAtUtc));

        var db = _mux.GetDatabase();
        var stopwatch = Stopwatch.StartNew();

        RedisResult geo;
        var geoStartedAt = Stopwatch.GetTimestamp();
        using var geoActivity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("redis.geosearch"));
        geoActivity?.SetTag("db.system", "redis");
        geoActivity?.SetTag("db.operation", "GEOSEARCH");
        geoActivity?.SetTag("radiusMeters", policy.RadiusMeters);
        geoActivity?.SetTag("scanLimit", policy.MaxDiscoveryScan);
        try
        {
            ct.ThrowIfCancellationRequested();
            // COUNT caps materialized rows (no ANY, so the closest members are selected
            // deterministically). Freshness filtering happens after discovery, but truncation is
            // reported as Incomplete so a stale-saturated cap cannot hide farther candidates.
            geo = await db.ExecuteAsync(
                "GEOSEARCH",
                CandidatesGeoKey,
                "FROMLONLAT",
                longitude.ToString("R", CultureInfo.InvariantCulture),
                latitude.ToString("R", CultureInfo.InvariantCulture),
                "BYRADIUS",
                policy.RadiusMeters.ToString("R", CultureInfo.InvariantCulture),
                "m",
                "ASC",
                "COUNT",
                policy.MaxDiscoveryScan,
                "WITHDIST").ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (TimeoutException ex)
        {
            RecordGeoQuery(geoStartedAt, geoActivity, "unavailable");
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }
        catch (RedisException ex)
        {
            RecordGeoQuery(geoStartedAt, geoActivity, "unavailable");
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }
        catch (ObjectDisposedException ex)
        {
            // Multiplexer disposed during shutdown: dependency gone, not a business result.
            RecordGeoQuery(geoStartedAt, geoActivity, "unavailable");
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }
        var geoDurationMs = Stopwatch.GetElapsedTime(geoStartedAt).TotalMilliseconds;
        geoActivity?.SetTag("queryDurationMs", geoDurationMs);
        geoActivity?.SetTag("queryOutcome", "ok");
        SafeTelemetry.Try(() => MatchingTelemetry.RedisGeoQueryDuration.Record(geoDurationMs,
            new KeyValuePair<string, object?>("outcome", "ok")));

        var members = ParseGeoMembers(geo, out int malformed);
        // Fewer rows than requested proves radius exhaustion; exactly the requested count
        // means members beyond the bound may exist.
        int scannedMembers = members.Count + malformed;
        bool scanComplete = scannedMembers < policy.MaxDiscoveryScan;
        ct.ThrowIfCancellationRequested();

        var candidates = new List<RawCandidate>(members.Count);
        int corrupt = malformed;
        try
        {
            // At most MetadataBatchSize simultaneous HGETALLs; each member is read once.
            for (int offset = 0; offset < members.Count; offset += MetadataBatchSize)
            {
                ct.ThrowIfCancellationRequested();
                int batchSize = Math.Min(MetadataBatchSize, members.Count - offset);
                var reads = new Task<MemberRead>[batchSize];
                for (int b = 0; b < batchSize; b++)
                    reads[b] = ReadOneAsync(db, MetaKey(members[offset + b].DriverId));
                var results = await Task.WhenAll(reads).ConfigureAwait(false);

                for (int b = 0; b < batchSize; b++)
                {
                    var raw = MapMember(members[offset + b], results[b]);
                    if (raw is null)
                        corrupt++;
                    else
                        candidates.Add(raw);
                }
            }

            ct.ThrowIfCancellationRequested();
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (TimeoutException ex)
        {
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }
        catch (RedisException ex)
        {
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }
        catch (ObjectDisposedException ex)
        {
            return new DiscoveryOutcome.DependencyUnavailable(ClassifyDependencyFailure(ex));
        }

        stopwatch.Stop();
        if (scanComplete)
            return new DiscoveryOutcome.Discovered(candidates, corrupt, stopwatch.Elapsed);
        return new DiscoveryOutcome.Incomplete(candidates, corrupt, stopwatch.Elapsed, scannedMembers);
    }

    private static void RecordGeoQuery(long startedAt, Activity? activity, string outcome)
    {
        var elapsedMs = Stopwatch.GetElapsedTime(startedAt).TotalMilliseconds;
        activity?.SetTag("queryDurationMs", elapsedMs);
        activity?.SetTag("queryOutcome", outcome);
        activity?.SetStatus(ActivityStatusCode.Error, outcome);
        SafeTelemetry.Try(() => MatchingTelemetry.RedisGeoQueryDuration.Record(elapsedMs,
            new KeyValuePair<string, object?>("outcome", outcome)));
    }

    private static void ValidatePickup(double latitude, double longitude)
    {
        if (double.IsNaN(latitude) || double.IsInfinity(latitude) ||
            double.IsNaN(longitude) || double.IsInfinity(longitude))
            throw new ArgumentException("Pickup coordinates must be finite.");
        if (latitude is < -90 or > 90)
            throw new ArgumentException($"Latitude must be in [-90, 90]; was {latitude.ToString("R", CultureInfo.InvariantCulture)}.");
        if (longitude is < -180 or > 180)
            throw new ArgumentException($"Longitude must be in [-180, 180]; was {longitude.ToString("R", CultureInfo.InvariantCulture)}.");
    }

    private static string ClassifyRedisFailure(RedisException ex) => ex switch
    {
        RedisConnectionException => "degraded:redis-unavailable",
        RedisServerException server when IsWrongType(server) => "degraded:projection-wrongtype",
        RedisServerException => "degraded:redis-error",
        _ => "degraded:redis-error",
    };

    /// <summary>
    /// Shared dependency-failure mapping. TimeoutException is matched before RedisException
    /// because StackExchange.Redis reports command timeouts as RedisTimeoutException, which
    /// derives from TimeoutException, not RedisException.
    /// </summary>
    internal static string ClassifyDependencyFailure(Exception ex) => ex switch
    {
        TimeoutException => "degraded:redis-timeout",
        RedisException redis => ClassifyRedisFailure(redis),
        ObjectDisposedException => "degraded:redis-shutdown",
        _ => throw new ArgumentOutOfRangeException(nameof(ex), ex, "Not a mapped dependency failure."),
    };

    private static bool IsWrongType(RedisServerException ex) =>
        ex.Message.Contains("WRONGTYPE", StringComparison.OrdinalIgnoreCase);

    private sealed record GeoMember(string DriverId, double DistanceMeters);

    private static List<GeoMember> ParseGeoMembers(RedisResult geo, out int malformed)
    {
        var members = new List<GeoMember>();
        malformed = 0;
        if (geo.IsNull)
            return members;

        RedisResult[] entries;
        try
        {
            entries = (RedisResult[])geo!;
        }
        catch (InvalidCastException)
        {
            malformed++;
            return members;
        }

        foreach (var entry in entries)
        {
            try
            {
                var pair = (RedisResult[])entry!;
                var driverId = (string?)pair[0];
                var distRaw = (string?)pair[1];
                if (string.IsNullOrWhiteSpace(driverId) ||
                    !double.TryParse(distRaw, NumberStyles.Float, CultureInfo.InvariantCulture, out var dist) ||
                    double.IsNaN(dist) || double.IsInfinity(dist) || dist < 0)
                {
                    malformed++;
                    continue;
                }

                members.Add(new GeoMember(driverId, dist));
            }
            catch (InvalidCastException)
            {
                malformed++;
            }
        }

        return members;
    }

    /// <summary>
    /// One member metadata read. A null <see cref="Hash"/> with <see cref="Corrupt"/> means only
    /// this member is unusable; connection-wide failures bubble to the caller.
    /// </summary>
    private sealed record MemberRead(HashEntry[]? Hash, bool Corrupt);

    /// <summary>
    /// Reads one member hash. Only a WRONGTYPE server error is member-local corruption; every
    /// other Redis failure bubbles as a whole-discovery failure so an outage can never look like
    /// an empty candidate set.
    /// </summary>
    private static async Task<MemberRead> ReadOneAsync(IDatabase db, string key)
    {
        try
        {
            return new MemberRead(await db.HashGetAllAsync(key).ConfigureAwait(false), Corrupt: false);
        }
        catch (RedisServerException ex) when (IsIsolatedMemberFailure(ex))
        {
            return new MemberRead(Hash: null, Corrupt: true);
        }
    }

    /// <summary>
    /// Member-vs-whole failure decision. Only WRONGTYPE is member-local; keep it narrow, since
    /// broadening it could turn an outage into a false empty result.
    /// </summary>
    internal static bool IsIsolatedMemberFailure(Exception ex) =>
        ex is RedisServerException server && IsWrongType(server);

    /// <summary>
    /// Maps one GEO member plus its projection hash to a raw candidate, or null (fail-closed)
    /// when metadata is missing or malformed. Versions are never invented.
    /// </summary>
    private static RawCandidate? MapMember(GeoMember member, MemberRead read)
    {
        if (read.Corrupt || read.Hash is not { Length: > 0 } hash)
            return null; // GEO member with no (usable) projection metadata: not a valid candidate.

        var fields = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var e in hash)
            fields[(string)e.Name!] = (string?)e.Value ?? string.Empty;

        if (!fields.TryGetValue("derivedStatus", out var status) || string.IsNullOrWhiteSpace(status))
            return null;

        int? version = null;
        if (fields.TryGetValue("aggregateVersion", out var versionRaw) &&
            int.TryParse(versionRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var v))
            version = v;
        // Unparsable version stays null: eligibility excludes it (never defaulted).

        DateTime? capturedAt = null;
        if (fields.TryGetValue("capturedAt", out var capturedRaw) &&
            DateTime.TryParse(capturedRaw, CultureInfo.InvariantCulture,
                DateTimeStyles.AdjustToUniversal | DateTimeStyles.AllowWhiteSpaces, out var ts))
            capturedAt = ts;
        // Unparsable timestamp stays null: eligibility excludes it.

        return new RawCandidate(member.DriverId, member.DistanceMeters, status, version, capturedAt, Capability: null);
    }
}
