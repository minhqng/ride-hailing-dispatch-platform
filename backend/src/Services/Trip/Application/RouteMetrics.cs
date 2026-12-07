using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Trip.Domain;

namespace Trip.Application;

// One resolved route measurement. RouteHash identifies the priced route
// closely enough to reject a materially different route while tolerating
// sub-100 m provider jitter on cache refresh. When stops are present they are
// part of the canonical hash, so the same endpoints with different intermediate
// stops can never redeem each other's quote.
public sealed record RouteMetrics(
    double DistanceMeters,
    double DurationSeconds,
    string Source,
    string RouteHash,
    string Provider)
{
    public const string SourceValhalla = "VALHALLA";
    public const string SourceStraightLine = "STRAIGHT_LINE";

    public static string ComputeRouteHash(
        GeoPoint pickup, GeoPoint dropoff, string serviceTier,
        double distanceMeters, string source, IReadOnlyList<GeoPoint>? stops = null)
    {
        var parts = new List<string>(12)
        {
            pickup.Latitude.ToString("F6", CultureInfo.InvariantCulture),
            pickup.Longitude.ToString("F6", CultureInfo.InvariantCulture),
            dropoff.Latitude.ToString("F6", CultureInfo.InvariantCulture),
            dropoff.Longitude.ToString("F6", CultureInfo.InvariantCulture),
        };

        // Omitted stops append nothing, keeping every pre-multi-stop route hash
        // byte-identical for quotes/trips created before this feature.
        if (stops is { Count: > 0 })
        {
            foreach (var stop in stops)
            {
                parts.Add("stop:" + stop.Latitude.ToString("F6", CultureInfo.InvariantCulture) +
                    ":" + stop.Longitude.ToString("F6", CultureInfo.InvariantCulture));
            }
        }

        parts.Add(serviceTier);
        // 100 m buckets keep provider noise out of quote invalidation.
        parts.Add(Math.Round(distanceMeters / 100d, MidpointRounding.AwayFromZero)
            .ToString("F0", CultureInfo.InvariantCulture));
        parts.Add(source);

        var canonical = string.Join('|', parts);
        var hash = SHA256.HashData(Encoding.UTF8.GetBytes(canonical));
        return Convert.ToHexString(hash).ToLowerInvariant();
    }
}

public sealed record RouteMetricsResult(RouteMetrics? Metrics, string? ErrorCode)
{
    public const string RouteUnavailable = "ROUTE_UNAVAILABLE";

    public static RouteMetricsResult Ok(RouteMetrics metrics) => new(metrics, null);

    public static RouteMetricsResult Unavailable() => new(null, RouteUnavailable);
}

public interface IRouteMetricsProvider
{
    // Stops are ordered intermediate points between pickup and dropoff. The
    // optional trailing position preserves every existing four-argument call.
    Task<RouteMetricsResult> GetAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken = default,
        IReadOnlyList<GeoPoint>? stops = null);
}

// Emergency straight-line provider. Used only in Development or when
// Pricing:AllowStraightLineFallback=true; never selected by default in
// Production. Duration is a deterministic estimate, not a traffic model.
// Multi-stop distance is the sum of every consecutive leg.
public sealed class StraightLineRouteMetricsProvider(PricingOptions options) : IRouteMetricsProvider
{
    private readonly PricingOptions _options = options
        ?? throw new ArgumentNullException(nameof(options));
    public const double AssumedSpeedKmPerHour = 25.0;

    public Task<RouteMetricsResult> GetAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken = default,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var distance = 0.0;
        var previous = pickup;
        if (stops is { Count: > 0 })
        {
            foreach (var stop in stops)
            {
                distance += GeoMath.HaversineMeters(
                    previous.Latitude, previous.Longitude,
                    stop.Latitude, stop.Longitude);
                previous = stop;
            }
        }

        distance += GeoMath.HaversineMeters(
            previous.Latitude, previous.Longitude,
            dropoff.Latitude, dropoff.Longitude);
        var duration = distance / 1000.0 / AssumedSpeedKmPerHour * 3600.0;

        return Task.FromResult(RouteMetricsResult.Ok(new RouteMetrics(
            distance,
            duration,
            RouteMetrics.SourceStraightLine,
            RouteMetrics.ComputeRouteHash(pickup, dropoff, serviceTier, distance,
                RouteMetrics.SourceStraightLine, stops),
            "haversine")));
    }
}
