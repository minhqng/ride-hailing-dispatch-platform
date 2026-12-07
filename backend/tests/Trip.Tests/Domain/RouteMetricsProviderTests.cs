using System.Net;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Caching.Memory;
using Microsoft.Extensions.Logging.Abstractions;
using Trip.Application;
using Trip.Domain;

namespace Trip.Tests.Domain;

// Valhalla /route adapter and route-source policy proofs. No network/Docker:
// a scripted HttpMessageHandler stands in for Valhalla.
public sealed class RouteMetricsProviderTests
{
    private static readonly GeoPoint Pickup = new(21.0287, 105.8524);
    private static readonly GeoPoint Dropoff = new(21.0313, 105.8128);

    private sealed class StubHandler(Func<HttpRequestMessage, HttpResponseMessage> respond)
        : HttpMessageHandler
    {
        public int Calls { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Calls++;
            return Task.FromResult(respond(request));
        }
    }

    private static HttpResponseMessage RouteOk(double km = 5.0, double seconds = 600) =>
        new(HttpStatusCode.OK)
        {
            Content = new StringContent(
                "{\"trip\":{\"summary\":{\"length\":" + km.ToString(System.Globalization.CultureInfo.InvariantCulture) +
                ",\"time\":" + seconds.ToString(System.Globalization.CultureInfo.InvariantCulture) + "}}}",
                Encoding.UTF8, "application/json"),
        };

    private static HttpResponseMessage RouteLegsOk(params (double Km, double Seconds)[] legs)
    {
        var json = legs.Select(leg =>
            "{\"summary\":{\"length\":" +
            leg.Km.ToString(System.Globalization.CultureInfo.InvariantCulture) + ",\"time\":" +
            leg.Seconds.ToString(System.Globalization.CultureInfo.InvariantCulture) + "}}");
        return new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StringContent(
                "{\"trip\":{\"legs\":[" + string.Join(',', json) + "]}}",
                Encoding.UTF8, "application/json"),
        };
    }

    private static PricingOptions Options() => new()
    {
        ValhallaBaseUrl = "http://valhalla:8002",
        RouteTimeoutSeconds = 1,
        RouteCacheMinutes = 5,
    };

    private static RouteMetricsProvider Provider(
        StubHandler handler, PricingOptions options, bool development)
    {
        var http = new HttpClient(handler) { BaseAddress = new Uri("http://valhalla:8002/") };
        return new RouteMetricsProvider(
            new ValhallaRouteClient(http, options),
            new MemoryCache(new MemoryCacheOptions()),
            options,
            development,
            NullLogger<RouteMetricsProvider>.Instance);
    }

    [Fact]
    public async Task ValhallaSuccess_UsesRouteDistanceAndDuration()
    {
        var handler = new StubHandler(_ => RouteOk(km: 4.913, seconds: 341.4));
        var options = Options();

        var result = await Provider(handler, options, development: false)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Car);

        Assert.NotNull(result.Metrics);
        Assert.Null(result.ErrorCode);
        Assert.Equal(4_913, result.Metrics!.DistanceMeters, 3);
        Assert.Equal(341.4, result.Metrics.DurationSeconds, 3);
        Assert.Equal(RouteMetrics.SourceValhalla, result.Metrics.Source);
        Assert.Equal("valhalla", result.Metrics.Provider);
        Assert.Equal(64, result.Metrics.RouteHash.Length);
    }

    [Fact]
    public async Task ValhallaFailure_InDevelopment_FallsBackToStraightLine()
    {
        var handler = new StubHandler(_ => new HttpResponseMessage(HttpStatusCode.BadGateway));
        var result = await Provider(handler, Options(), development: true)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Motorbike);

        Assert.NotNull(result.Metrics);
        Assert.Equal(RouteMetrics.SourceStraightLine, result.Metrics!.Source);
        Assert.True(result.Metrics.DistanceMeters > 0);
        Assert.True(result.Metrics.DurationSeconds > 0);
    }

    [Fact]
    public async Task ValhallaFailure_InProduction_FailsClosed()
    {
        var handler = new StubHandler(_ => new HttpResponseMessage(HttpStatusCode.BadGateway));
        var result = await Provider(handler, Options(), development: false)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Motorbike);

        Assert.Null(result.Metrics);
        Assert.Equal(RouteMetricsResult.RouteUnavailable, result.ErrorCode);
    }

    [Fact]
    public async Task ValhallaFailure_ProductionExplicitOverride_AllowsFallback()
    {
        var handler = new StubHandler(_ => new HttpResponseMessage(HttpStatusCode.BadGateway));
        var options = Options();
        options.AllowStraightLineFallback = true;

        var result = await Provider(handler, options, development: false)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Car);

        Assert.NotNull(result.Metrics);
        Assert.Equal(RouteMetrics.SourceStraightLine, result.Metrics!.Source);
    }

    [Fact]
    public async Task RepeatedPoints_AreServedFromCache()
    {
        var handler = new StubHandler(_ => RouteOk());
        var provider = Provider(handler, Options(), development: false);

        var first = await provider.GetAsync(Pickup, Dropoff, TripServiceTier.Car);
        var second = await provider.GetAsync(Pickup, Dropoff, TripServiceTier.Car);

        Assert.Equal(first.Metrics!.RouteHash, second.Metrics!.RouteHash);
        Assert.Equal(1, handler.Calls);
    }

    [Fact]
    public async Task ValhallaRequest_UsesTierCostingAndKilometers()
    {
        string? body = null;
        var handler = new StubHandler(request =>
        {
            body = request.Content!.ReadAsStringAsync().GetAwaiter().GetResult();
            return RouteOk();
        });

        await Provider(handler, Options(), development: false)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Motorbike);

        Assert.Contains("\"costing\":\"motorcycle\"", body);
        Assert.Contains("\"units\":\"kilometers\"", body);
    }

    [Fact]
    public async Task MultiStopRoute_SendsOrderedWaypoints_AndSumsLegs()
    {
        string? body = null;
        var stop = new GeoPoint(21.0300, 105.8300);
        var handler = new StubHandler(request =>
        {
            body = request.Content!.ReadAsStringAsync().GetAwaiter().GetResult();
            return RouteLegsOk((1.0, 100), (2.0, 200), (3.0, 300));
        });

        var result = await Provider(handler, Options(), development: false)
            .GetAsync(Pickup, Dropoff, TripServiceTier.Car, stops: [stop]);

        Assert.NotNull(result.Metrics);
        Assert.Equal(6_000, result.Metrics!.DistanceMeters, 3);
        Assert.Equal(600, result.Metrics.DurationSeconds, 3);

        using var request = JsonDocument.Parse(body!);
        var locations = request.RootElement.GetProperty("locations");
        Assert.Equal(3, locations.GetArrayLength());
        Assert.Equal(Pickup.Latitude, locations[0].GetProperty("lat").GetDouble());
        Assert.Equal(stop.Latitude, locations[1].GetProperty("lat").GetDouble());
        Assert.Equal(stop.Longitude, locations[1].GetProperty("lon").GetDouble());
        Assert.Equal(Dropoff.Latitude, locations[2].GetProperty("lat").GetDouble());
    }

    [Fact]
    public void RouteHash_IncludesOrderedStops()
    {
        var stop = new GeoPoint(21.0300, 105.8300);
        var without = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 5_000, RouteMetrics.SourceValhalla);
        var withStop = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 5_000, RouteMetrics.SourceValhalla, [stop]);
        var withSameStop = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 5_000, RouteMetrics.SourceValhalla, [stop]);

        Assert.NotEqual(without, withStop);
        Assert.Equal(withStop, withSameStop);
    }

    [Fact]
    public void RouteHash_IgnoresSubHundredMeterJitter_AndRejectsDifferentRoute()
    {
        var a = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 4_913, RouteMetrics.SourceValhalla);
        var jitter = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 4_940, RouteMetrics.SourceValhalla);
        var different = RouteMetrics.ComputeRouteHash(
            Pickup, Dropoff, TripServiceTier.Car, 5_500, RouteMetrics.SourceValhalla);

        Assert.Equal(a, jitter);
        Assert.NotEqual(a, different);
    }
}
