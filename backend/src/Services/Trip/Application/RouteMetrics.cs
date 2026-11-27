using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Trip.Domain;

namespace Trip.Application;

// One resolved route measurement. RouteHash identifies the priced route
// closely enough to reject a materially different route while tolerating
// sub-100 m provider jitter on cache refresh.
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
        double distanceMeters, string source)
    {
        var canonical = string.Join('|',
            pickup.Latitude.ToString("F6", CultureInfo.InvariantCulture),
            pickup.Longitude.ToString("F6", CultureInfo.InvariantCulture),
            dropoff.Latitude.ToString("F6", CultureInfo.InvariantCulture),
            dropoff.Longitude.ToString("F6", CultureInfo.InvariantCulture),
            serviceTier,
            // 100 m buckets keep provider noise out of quote invalidation.
            Math.Round(distanceMeters / 100d, MidpointRounding.AwayFromZero)
                .ToString("F0", CultureInfo.InvariantCulture),
            source);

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
    Task<RouteMetricsResult> GetAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken = default);
}

// Emergency straight-line provider. Used only in Development or when
// Pricing:AllowStraightLineFallback=true; never selected by default in
// Production. Duration is a deterministic estimate, not a traffic model.
public sealed class StraightLineRouteMetricsProvider(PricingOptions options) : IRouteMetricsProvider
{
    private readonly PricingOptions _options = options
        ?? throw new ArgumentNullException(nameof(options));
    public const double AssumedSpeedKmPerHour = 25.0;

    public Task<RouteMetricsResult> GetAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken = default)
    {
        var distance = GeoMath.HaversineMeters(
            pickup.Latitude, pickup.Longitude,
            dropoff.Latitude, dropoff.Longitude);
        var duration = distance / 1000.0 / AssumedSpeedKmPerHour * 3600.0;

        return Task.FromResult(RouteMetricsResult.Ok(new RouteMetrics(
            distance,
            duration,
            RouteMetrics.SourceStraightLine,
            RouteMetrics.ComputeRouteHash(pickup, dropoff, serviceTier, distance,
                RouteMetrics.SourceStraightLine),
            "haversine")));
    }
}
