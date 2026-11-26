using RideHailing.Observability;
using System.Diagnostics;
using System.Globalization;
using Matching.Application;
using Matching.Domain;
using StackExchange.Redis;

namespace Matching.Infrastructure;

/// <summary>
/// Narrow discovery outcome. Redis failure is infrastructure uncertainty
/// (<see cref="DependencyUnavailable"/>), never an empty candidate set and
/// never NO_DRIVER (03 REL-12). A bounded scan that hits its hard limit
/// without exhausting the radius is <see cref="Incomplete"/>: partial raw
/// candidates, truthfully truncated — never complete absence. No durable
/// effect exists in Slice 1.
/// </summary>
public abstract record DiscoveryOutcome
{
    public sealed record Discovered(
        IReadOnlyList<RawCandidate> Candidates,
        int CorruptExcluded,
        TimeSpan QueryDuration) : DiscoveryOutcome;

    /// <summary>
    /// The hard scan bound (<see cref="MatchingPolicy.MaxDiscoveryScan"/>) was
    /// reached before radius exhaustion, so unscanned members may exist.
    /// Carries the truncated raw candidates plus the materialized row count.
    /// Callers must not rank or present this as exhaustive, and must never
    /// interpret it as NO_DRIVER or authoritative absence.
    /// </summary>
    public sealed record Incomplete(
        IReadOnlyList<RawCandidate> Candidates,
        int CorruptExcluded,
        TimeSpan QueryDuration,
        int ScannedMembers) : DiscoveryOutcome;

    public sealed record DependencyUnavailable(string Reason) : DiscoveryOutcome;
}

/// <summary>
/// Redis GEO candidate discovery (B-W05-01): bounded closest-first GEOSEARCH
/// over the W4 derived projection, then bounded-batched metadata reads.
/// Advisory only — the GEO search plus later HGETALL reads are not one atomic
/// snapshot, which is acceptable because Redis is discovery (W6 Driver
/// authority revalidates per RHI-007) and handling is fail-closed: unparsable
/// members are dropped, never fabricated.
///
/// Bounding model (F1): one GEOSEARCH with COUNT = MaxDiscoveryScan (never ANY,
/// so results stay closest-first deterministic) bounds GEO rows materialized;
/// metadata reads are one HGETALL per materialized row, issued in fixed-size
/// batches bounding in-flight operations. Fewer rows than requested proves
/// radius exhaustion (complete); exactly the requested count means unscanned
/// members may exist (Incomplete, never NO_DRIVER).
///
/// Server-work honesty: COUNT bounds returned rows and all client-side fan-out,
/// but Redis may still traverse radius matches to select the closest ones.
/// No O(1) server-CPU claim is made; the repair eliminates the pathological
/// 1-request-to-N-application-commands fan-out, not server traversal.
///
/// Key/field names copy the stable W4 contract values
/// (driver:candidates, driver:projection:{id}, derivedStatus,
/// aggregateVersion, capturedAt). No Driver assembly reference by design.
/// </summary>
public sealed class CandidateDiscoveryAdapter : ICandidateDiscoverySource
{
    public const string CandidatesGeoKey = "driver:candidates";

    /// <summary>
    /// Maximum simultaneous metadata reads. Fixed (not request-controlled);
    /// bounds in-flight HGETALL operations per computation.
    /// </summary>
    public const int MetadataBatchSize = 50;

    private readonly IConnectionMultiplexer _mux;

    public CandidateDiscoveryAdapter(IConnectionMultiplexer mux)
    {
        _mux = mux ?? throw new ArgumentNullException(nameof(mux));
    }

    public static string MetaKey(string driverId) => $"driver:projection:{driverId}";

    /// <summary>
    /// Discovers raw candidates near (<paramref name="latitude"/>,
    /// <paramref name="longitude"/>). Cancellation is the caller's: a
    /// requested <paramref name="ct"/> propagates as
    /// <see cref="OperationCanceledException"/>, never mapped to a business
    /// result; a dependency timeout surfaces as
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
            // Bounded closest-first scan: COUNT caps materialized rows; WITHOUT ANY
            // Redis still selects the closest members deterministically. Freshness
            // filtering happens after discovery, but truncation is represented as
            // Incomplete (never complete-empty), so a stale-saturated cap cannot
            // silently hide farther eligible candidates.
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
        // Completion detection: fewer rows than requested proves radius exhaustion
        // for this query shape. Exactly the requested count means members beyond
        // the bound may exist (advisory consistency applies either way).
        int scannedMembers = members.Count + malformed;
        bool scanComplete = scannedMembers < policy.MaxDiscoveryScan;
        ct.ThrowIfCancellationRequested();

        var candidates = new List<RawCandidate>(members.Count);
        int corrupt = malformed;
        try
        {
            // Bounded batches: at most MetadataBatchSize simultaneous HGETALLs.
            // Each member is read exactly once (single bounded pass, no re-fetch).
            // No Task.Run: Redis async I/O only.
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
    /// Single dependency-failure mapping shared by both discovery phases and by
    /// deterministic tests. TimeoutException is matched BEFORE RedisException
    /// because StackExchange.Redis 3.3.1 reports command timeouts as
    /// RedisTimeoutException, which derives from System.TimeoutException — not
    /// from RedisException — so a RedisException-only catch would let true
    /// timeouts escape as unhandled exceptions.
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
    /// One member metadata read. A null <see cref="Hash"/> with
    /// <see cref="Corrupt"/> means the member alone is unusable (missing or
    /// unparsable shape, including a wrong-typed metadata key); connection-wide
    /// failures are never represented here — they bubble to the caller.
    /// </summary>
    private sealed record MemberRead(HashEntry[]? Hash, bool Corrupt);

    /// <summary>
    /// Reads one member hash with narrow per-member isolation. Only a
    /// wrong-typed metadata key (RedisServerException carrying WRONGTYPE) is
    /// member-local corruption: it degrades that member, never the radius.
    /// Every other Redis failure (connection loss, timeout, unexpected server
    /// error) bubbles as a whole-discovery dependency failure, so an outage
    /// can never masquerade as a complete empty candidate set. The GEO index
    /// itself is untouched by this isolation and still fails whole-discovery.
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
    /// Member-vs-whole failure decision, single-sourced for the
    /// <see cref="ReadOneAsync"/> catch filter and deterministic tests. Only
    /// WRONGTYPE server errors are member-local; everything else stays
    /// whole-discovery. Narrow by construction: broadening this predicate
    /// could turn an outage into a false complete-empty result.
    /// </summary>
    internal static bool IsIsolatedMemberFailure(Exception ex) =>
        ex is RedisServerException server && IsWrongType(server);

    /// <summary>
    /// Maps one GEO member plus its projection hash to a raw candidate.
    /// Returns null (fail-closed drop) when metadata is missing or malformed.
    /// Versions are never invented; capability is absent in the W4 projection.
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
