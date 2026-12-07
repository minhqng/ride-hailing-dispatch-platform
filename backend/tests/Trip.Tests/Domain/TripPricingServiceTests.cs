using Trip.Application;
using Trip.Domain;

namespace Trip.Tests.Domain;

// Application pricing orchestration: promo lookup, route failure policy and
// surge resolution. Pure/in-memory, no web host.
public sealed class TripPricingServiceTests
{
    private sealed class NullRouteProvider : IRouteMetricsProvider
    {
        public Task<RouteMetricsResult> GetAsync(
            GeoPoint pickup, GeoPoint dropoff, string serviceTier,
            CancellationToken cancellationToken = default,
            IReadOnlyList<GeoPoint>? stops = null) =>
            Task.FromResult(RouteMetricsResult.Unavailable());
    }

    private sealed class StraightRouteProvider(PricingOptions options) : IRouteMetricsProvider
    {
        private readonly StraightLineRouteMetricsProvider _inner = new(options);

        public Task<RouteMetricsResult> GetAsync(
            GeoPoint pickup, GeoPoint dropoff, string serviceTier,
            CancellationToken cancellationToken = default,
            IReadOnlyList<GeoPoint>? stops = null) =>
            _inner.GetAsync(pickup, dropoff, serviceTier, cancellationToken, stops);
    }

    private static PricingOptions WithPromo()
    {
        var options = PricingTestData.Options();
        options.Promos =
        [
            new PromoOptions
            {
                Code = "toi10",
                Percent = 10,
                MaxDiscountMinor = 20_000,
                MinSubtotalMinor = 0,
                ValidFromUtc = PricingTestData.At.AddDays(-1),
                ValidToUtc = PricingTestData.At.AddDays(1),
            },
        ];
        options.Validate();
        return options;
    }

    [Fact]
    public async Task PromoCode_IsCaseInsensitive_AndReportedCanonically()
    {
        var options = WithPromo();
        var service = new TripPricingService(options, new StraightRouteProvider(options));

        var outcome = await service.PriceAsync(
            PricingTestData.Pickup, PricingTestData.Dropoff, PricingTestData.At,
            TripServiceTier.Car, "ToI10");

        Assert.Equal(PricingStatus.Priced, outcome.Status);
        Assert.Equal("TOI10", outcome.Pricing!.PromoCode);
        Assert.True(outcome.Pricing.PromoDiscountMinor > 0);
    }

    [Fact]
    public async Task InvalidPromo_IsRejected_NotIgnored()
    {
        var options = WithPromo();
        var service = new TripPricingService(options, new StraightRouteProvider(options));

        var outcome = await service.PriceAsync(
            PricingTestData.Pickup, PricingTestData.Dropoff, PricingTestData.At,
            TripServiceTier.Car, "NOPE");

        Assert.Equal(PricingStatus.PromoRejected, outcome.Status);
        Assert.Equal("PROMO_INVALID", outcome.ErrorCode);
    }

    [Fact]
    public async Task ExpiredPromo_IsRejected()
    {
        var options = WithPromo();
        var service = new TripPricingService(options, new StraightRouteProvider(options));

        var outcome = await service.PriceAsync(
            PricingTestData.Pickup, PricingTestData.Dropoff, PricingTestData.At.AddDays(2),
            TripServiceTier.Car, "TOI10");

        Assert.Equal(PricingStatus.PromoRejected, outcome.Status);
    }

    [Fact]
    public async Task RouteUnavailable_FailsClosed_WithNoStraightLinePrice()
    {
        var options = PricingTestData.Options();
        var service = new TripPricingService(options, new NullRouteProvider());

        var outcome = await service.PriceAsync(
            PricingTestData.Pickup, PricingTestData.Dropoff, PricingTestData.At,
            TripServiceTier.Car, null);

        Assert.Equal(PricingStatus.RouteUnavailable, outcome.Status);
        Assert.Equal("ROUTE_UNAVAILABLE", outcome.ErrorCode);
        Assert.Null(outcome.Pricing);
    }

    [Fact]
    public async Task SurgeConfig_IsAppliedByServerAtConfiguredWindow()
    {
        var options = PricingTestData.Options(surgeEnabled: true);
        options.Surge.StartHourLocal = 17;
        options.Surge.EndHourLocalExclusive = 20;
        options.Surge.Bps = 2_000;
        var service = new TripPricingService(options, new StraightRouteProvider(options));

        // 10:00Z == 17:00 Hanoi.
        var outcome = await service.PriceAsync(
            PricingTestData.Pickup, PricingTestData.Dropoff,
            new DateTime(2026, 11, 27, 10, 0, 0, DateTimeKind.Utc),
            TripServiceTier.Motorbike, null);

        Assert.Equal(PricingStatus.Priced, outcome.Status);
        Assert.Equal(2_000, outcome.Pricing!.SurgeBps);
        Assert.True(outcome.Pricing.SurgeMinor > 0);
    }
}
