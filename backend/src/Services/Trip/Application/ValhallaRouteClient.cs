using System.Net.Http.Json;
using System.Text.Json;
using Trip.Domain;

namespace Trip.Application;

// Thin Valhalla /route adapter. Timeout/caching/fallback decisions live in
// RouteMetricsProvider; this class only performs one HTTP exchange and maps a
// successful response to route distance/duration. Intermediate stops become
// ordered Valhalla locations between pickup and dropoff; the returned trip is
// the full pickup -> stops -> dropoff route (legs summed when present).
public sealed class ValhallaRouteClient(HttpClient client, PricingOptions options)
{
    public async Task<RouteMetrics?> TryRouteAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var locations = new List<object>(2 + (stops?.Count ?? 0))
        {
            new { lat = pickup.Latitude, lon = pickup.Longitude },
        };
        if (stops is { Count: > 0 })
        {
            foreach (var stop in stops)
            {
                locations.Add(new { lat = stop.Latitude, lon = stop.Longitude });
            }
        }
        locations.Add(new { lat = dropoff.Latitude, lon = dropoff.Longitude });

        var request = new
        {
            locations,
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
            !TryReadDistanceAndDuration(trip, out var distanceKm, out var durationSeconds))
        {
            return null;
        }

        var distanceMeters = distanceKm * 1000.0;
        return new RouteMetrics(
            distanceMeters,
            durationSeconds,
            RouteMetrics.SourceValhalla,
            RouteMetrics.ComputeRouteHash(pickup, dropoff, serviceTier, distanceMeters,
                RouteMetrics.SourceValhalla, stops),
            "valhalla");
    }

    // A multi-point Valhalla route carries one leg per consecutive pair. Sum
    // the legs so the measurement explicitly covers every waypoint; fall back
    // to trip.summary for single-point responses that omit legs.
    private static bool TryReadDistanceAndDuration(
        JsonElement trip, out double distanceKm, out double durationSeconds)
    {
        distanceKm = 0;
        durationSeconds = 0;

        if (trip.TryGetProperty("legs", out var legs) &&
            legs.ValueKind == JsonValueKind.Array &&
            legs.GetArrayLength() > 0)
        {
            var totalKm = 0.0;
            var totalSeconds = 0.0;
            var complete = true;
            foreach (var leg in legs.EnumerateArray())
            {
                if (!leg.TryGetProperty("summary", out var summary) ||
                    !TryReadSummary(summary, out var legKm, out var legSeconds))
                {
                    complete = false;
                    break;
                }

                totalKm += legKm;
                totalSeconds += legSeconds;
            }

            if (complete)
            {
                distanceKm = totalKm;
                durationSeconds = totalSeconds;
                return true;
            }
        }

        return trip.TryGetProperty("summary", out var tripSummary) &&
            TryReadSummary(tripSummary, out distanceKm, out durationSeconds);
    }

    private static bool TryReadSummary(
        JsonElement summary, out double distanceKm, out double durationSeconds)
    {
        distanceKm = 0;
        durationSeconds = 0;
        return summary.TryGetProperty("length", out var length) &&
            summary.TryGetProperty("time", out var time) &&
            length.TryGetDouble(out distanceKm) &&
            time.TryGetDouble(out durationSeconds) &&
            double.IsFinite(distanceKm) && distanceKm >= 0 &&
            double.IsFinite(durationSeconds) && durationSeconds >= 0;
    }
}
