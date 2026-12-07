using System.Globalization;
using System.Text.Json;
using Microsoft.Extensions.Caching.Memory;
using Microsoft.Extensions.Logging;
using Trip.Domain;

namespace Trip.Application;

// Route source policy:
//   1. serve a cache hit for the rounded pickup/dropoff/stops + tier;
//   2. call Valhalla with a bounded 2 s (configurable) timeout;
//   3. on any failure, fall back to Haversine only in Development or when
//      Pricing:AllowStraightLineFallback=true;
//   4. otherwise fail closed with ROUTE_UNAVAILABLE.
//
// Cache keys round coordinates to 5 decimals (~1.1 m) so repeated quote/create
// calls for the same logical points do not re-hit Valhalla. Ordered stops are
// part of the key and the route hash, so a different stop set is a different
// route.
public sealed class RouteMetricsProvider(
    ValhallaRouteClient valhalla,
    IMemoryCache cache,
    PricingOptions options,
    bool development,
    ILogger<RouteMetricsProvider> logger) : IRouteMetricsProvider
{
    private readonly StraightLineRouteMetricsProvider _straightLine = new(options);

    public async Task<RouteMetricsResult> GetAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        CancellationToken cancellationToken = default,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var cacheKey = CacheKey(pickup, dropoff, serviceTier, stops);
        if (cache.TryGetValue(cacheKey, out RouteMetrics? cached) && cached is not null)
            return RouteMetricsResult.Ok(cached);

        if (!string.IsNullOrWhiteSpace(options.ValhallaBaseUrl))
        {
            try
            {
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
                timeout.CancelAfter(TimeSpan.FromSeconds(options.RouteTimeoutSeconds));
                var metrics = await valhalla.TryRouteAsync(
                    pickup, dropoff, serviceTier, timeout.Token, stops).ConfigureAwait(false);
                if (metrics is not null)
                {
                    Cache(cacheKey, metrics);
                    return RouteMetricsResult.Ok(metrics);
                }
            }
            catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                logger.LogWarning("Valhalla route timed out after {TimeoutSeconds}s.", options.RouteTimeoutSeconds);
            }
            catch (Exception ex) when (ex is HttpRequestException or JsonException or InvalidOperationException)
            {
                logger.LogWarning(ex, "Valhalla route failed.");
            }
        }

        if ((development && options.StraightLineFallbackInDevelopment) ||
            options.AllowStraightLineFallback)
        {
            var fallback = await _straightLine.GetAsync(
                pickup, dropoff, serviceTier, cancellationToken, stops).ConfigureAwait(false);
            return fallback;
        }

        return RouteMetricsResult.Unavailable();
    }

    private void Cache(string key, RouteMetrics metrics)
    {
        if (options.RouteCacheMinutes <= 0) return;
        cache.Set(key, metrics, TimeSpan.FromMinutes(options.RouteCacheMinutes));
    }

    private static string CacheKey(
        GeoPoint pickup, GeoPoint dropoff, string serviceTier, IReadOnlyList<GeoPoint>? stops)
    {
        var key = string.Join('|',
            pickup.Latitude.ToString("F5", CultureInfo.InvariantCulture),
            pickup.Longitude.ToString("F5", CultureInfo.InvariantCulture),
            dropoff.Latitude.ToString("F5", CultureInfo.InvariantCulture),
            dropoff.Longitude.ToString("F5", CultureInfo.InvariantCulture),
            serviceTier);

        if (stops is { Count: > 0 })
        {
            foreach (var stop in stops)
            {
                key += "|s:" +
                    stop.Latitude.ToString("F5", CultureInfo.InvariantCulture) + "," +
                    stop.Longitude.ToString("F5", CultureInfo.InvariantCulture);
            }
        }

        return key;
    }
}
