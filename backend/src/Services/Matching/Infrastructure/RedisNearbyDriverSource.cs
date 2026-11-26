using System.Globalization;
using Matching.Application;
using Matching.Domain;
using StackExchange.Redis;

namespace Matching.Infrastructure;

/// <summary>
/// Bounded nearby projection reader over the same W4 Redis GEO contract used
/// by candidate discovery (<c>driver:candidates</c> plus
/// <c>driver:projection:{id}</c>). Deliberately read-only and separate from
/// <see cref="CandidateDiscoveryAdapter"/> so matching dispatch semantics and
/// reservation behavior cannot change with this read API.
///
/// Exact coordinates and driver ids are read server-side only to apply
/// eligibility and grid aggregation. They never leave this class except as
/// internal <see cref="NearbyDriverPoint"/> evidence; the API projection
/// removes identity and quantizes position.
/// </summary>
public sealed class RedisNearbyDriverSource : INearbyDriverSource
{
    private readonly IConnectionMultiplexer _mux;

    public RedisNearbyDriverSource(IConnectionMultiplexer mux)
    {
        _mux = mux ?? throw new ArgumentNullException(nameof(mux));
    }

    public async Task<NearbyDiscoveryResult> FindAsync(
        NearbyDriverQuery query,
        DateTime evaluatedAtUtc,
        CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(query);
        if (evaluatedAtUtc == default)
            throw new ArgumentException("An explicit evaluation instant is required.", nameof(evaluatedAtUtc));

        var db = _mux.GetDatabase();
        RedisResult geo;
        try
        {
            ct.ThrowIfCancellationRequested();
            geo = await db.ExecuteAsync(
                "GEOSEARCH",
                CandidateDiscoveryAdapter.CandidatesGeoKey,
                "FROMLONLAT",
                query.Longitude.ToString("R", CultureInfo.InvariantCulture),
                query.Latitude.ToString("R", CultureInfo.InvariantCulture),
                "BYRADIUS",
                query.RadiusMeters.ToString("R", CultureInfo.InvariantCulture),
                "m",
                "ASC",
                "COUNT",
                NearbyDriversPolicy.MaxScan,
                "WITHDIST",
                "WITHCOORD").ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex) when (ex is TimeoutException or RedisException or ObjectDisposedException)
        {
            return new NearbyDiscoveryResult.DependencyUnavailable(
                CandidateDiscoveryAdapter.ClassifyDependencyFailure(ex));
        }

        var entries = ParseGeoEntries(geo, out var malformed);
        var scanTruncated = entries.Count + malformed >= NearbyDriversPolicy.MaxScan;
        ct.ThrowIfCancellationRequested();

        var policy = new MatchingPolicy(
            MatchingPolicy.SupportedVersion,
            query.RadiusMeters,
            query.MaxResults,
            NearbyDriversPolicy.FreshnessThreshold,
            RequiredCapability: null,
            NearbyDriversPolicy.MaxScan);

        var points = new List<NearbyDriverPoint>(entries.Count);
        try
        {
            for (var offset = 0; offset < entries.Count; offset += CandidateDiscoveryAdapter.MetadataBatchSize)
            {
                ct.ThrowIfCancellationRequested();
                var batchSize = Math.Min(
                    CandidateDiscoveryAdapter.MetadataBatchSize,
                    entries.Count - offset);
                var reads = new Task<HashEntry[]?>[batchSize];
                for (var i = 0; i < batchSize; i++)
                {
                    reads[i] = ReadHashAsync(
                        db,
                        CandidateDiscoveryAdapter.MetaKey(entries[offset + i].DriverId));
                }

                var hashes = await Task.WhenAll(reads).ConfigureAwait(false);
                for (var i = 0; i < batchSize; i++)
                {
                    var entry = entries[offset + i];
                    if (!IsEligible(entry, hashes[i], policy, evaluatedAtUtc))
                        continue;

                    points.Add(new NearbyDriverPoint(
                        entry.DriverId,
                        entry.Latitude,
                        entry.Longitude,
                        entry.DistanceMeters));
                }
            }

            ct.ThrowIfCancellationRequested();
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex) when (ex is TimeoutException or RedisException or ObjectDisposedException)
        {
            return new NearbyDiscoveryResult.DependencyUnavailable(
                CandidateDiscoveryAdapter.ClassifyDependencyFailure(ex));
        }

        return new NearbyDiscoveryResult.Found(points, scanTruncated);
    }

    private static async Task<HashEntry[]?> ReadHashAsync(IDatabase db, string key)
    {
        try
        {
            return await db.HashGetAllAsync(key).ConfigureAwait(false);
        }
        catch (RedisServerException ex) when (CandidateDiscoveryAdapter.IsIsolatedMemberFailure(ex))
        {
            // A wrong-typed/missing projection row excludes that member only.
            return null;
        }
    }

    private static bool IsEligible(
        GeoEntry entry,
        HashEntry[]? hash,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc)
    {
        if (hash is not { Length: > 0 })
            return false;

        var fields = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var field in hash)
            fields[(string)field.Name!] = (string?)field.Value ?? string.Empty;

        if (!fields.TryGetValue("derivedStatus", out var status) || string.IsNullOrWhiteSpace(status))
            return false;

        int? version = null;
        if (fields.TryGetValue("aggregateVersion", out var versionRaw) &&
            int.TryParse(versionRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var parsedVersion))
            version = parsedVersion;

        DateTime? capturedAt = null;
        if (fields.TryGetValue("capturedAt", out var capturedRaw) &&
            DateTime.TryParse(
                capturedRaw,
                CultureInfo.InvariantCulture,
                DateTimeStyles.AdjustToUniversal | DateTimeStyles.AllowWhiteSpaces,
                out var parsedCapturedAt))
            capturedAt = parsedCapturedAt;

        var raw = new RawCandidate(
            entry.DriverId,
            entry.DistanceMeters,
            status,
            version,
            capturedAt,
            Capability: null);

        return CandidateEligibility.Evaluate(raw, policy, evaluatedAtUtc) == EligibilityOutcome.Eligible;
    }

    private sealed record GeoEntry(
        string DriverId,
        double DistanceMeters,
        double Latitude,
        double Longitude);

    private static List<GeoEntry> ParseGeoEntries(RedisResult geo, out int malformed)
    {
        var entries = new List<GeoEntry>();
        malformed = 0;
        if (geo.IsNull)
            return entries;

        RedisResult[] rows;
        try
        {
            rows = (RedisResult[])geo!;
        }
        catch (InvalidCastException)
        {
            malformed++;
            return entries;
        }

        foreach (var row in rows)
        {
            try
            {
                var parts = (RedisResult[])row!;
                var driverId = (string?)parts[0];
                var distanceRaw = (string?)parts[1];
                var coordinate = (RedisResult[])parts[2]!;
                if (string.IsNullOrWhiteSpace(driverId) ||
                    !double.TryParse(distanceRaw, NumberStyles.Float, CultureInfo.InvariantCulture, out var distance) ||
                    !double.IsFinite(distance) || distance < 0 ||
                    coordinate.Length < 2 ||
                    !double.TryParse((string?)coordinate[0], NumberStyles.Float, CultureInfo.InvariantCulture, out var longitude) ||
                    !double.TryParse((string?)coordinate[1], NumberStyles.Float, CultureInfo.InvariantCulture, out var latitude) ||
                    !double.IsFinite(longitude) || !double.IsFinite(latitude))
                {
                    malformed++;
                    continue;
                }

                entries.Add(new GeoEntry(driverId, distance, latitude, longitude));
            }
            catch (InvalidCastException)
            {
                malformed++;
            }
        }

        return entries;
    }
}
