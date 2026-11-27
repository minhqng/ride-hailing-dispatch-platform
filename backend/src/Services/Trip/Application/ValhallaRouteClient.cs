using System.Net.Http.Json;
using System.Text.Json;
using Trip.Domain;

namespace Trip.Application;

// Thin Valhalla /route adapter. Timeout/caching/fallback decisions live in
// RouteMetricsProvider; this class only performs one HTTP exchange and maps a
// successful response to route distance/duration.
public sealed class ValhallaRouteClient(HttpClient client, PricingOptions options)
{
    public async Task<RouteMetrics?> TryRouteAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken)
    {
        var request = new
        {
            locations = new[]
            {
                new { lat = pickup.Latitude, lon = pickup.Longitude },
                new { lat = dropoff.Latitude, lon = dropoff.Longitude },
            },
            costing = options.CostingFor(serviceTier),
            units = "kilometers",
        };

        using var response = await client.PostAsJsonAsync("route", request, cancellationToken)
            .ConfigureAwait(false);
        if (!response.IsSuccessStatusCode) return null;

        await using var stream = await response.Content.ReadAsStreamAsync(cancellationToken)
            .ConfigureAwait(false);
        using var document = await JsonDocument.ParseAsync(stream, cancellationToken: cancellationToken)
            .ConfigureAwait(false);

        if (!document.RootElement.TryGetProperty("trip", out var trip) ||
            !trip.TryGetProperty("summary", out var summary) ||
            !summary.TryGetProperty("length", out var length) ||
            !summary.TryGetProperty("time", out var time) ||
            !length.TryGetDouble(out var distanceKm) ||
            !time.TryGetDouble(out var durationSeconds) ||
            !double.IsFinite(distanceKm) || distanceKm < 0 ||
            !double.IsFinite(durationSeconds) || durationSeconds < 0)
        {
            return null;
        }

        var distanceMeters = distanceKm * 1000.0;
        return new RouteMetrics(
            distanceMeters,
            durationSeconds,
            RouteMetrics.SourceValhalla,
            RouteMetrics.ComputeRouteHash(pickup, dropoff, serviceTier, distanceMeters,
                RouteMetrics.SourceValhalla),
            "valhalla");
    }
}
