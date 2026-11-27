using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Domain.Pricing;

namespace Trip.Tests;

// Shared deterministic p1-v1 pricing fixture for tests. Surge is off and no
// promos are configured unless a test builds its own options.
public static class PricingTestData
{
    public static readonly DateTime At = new(2026, 11, 27, 8, 0, 0, DateTimeKind.Utc);

    public static GeoPoint Pickup { get; } = new(10.772, 106.698);

    public static GeoPoint Dropoff { get; } = new(10.818, 106.652);

    public static double FixtureDistanceMeters =>
        GeoMath.HaversineMeters(
            Pickup.Latitude, Pickup.Longitude,
            Dropoff.Latitude, Dropoff.Longitude);

    public static double FixtureDurationSeconds =>
        FixtureDistanceMeters / 1000.0 / 25.0 * 3600.0;

    public static PricingOptions Options(bool surgeEnabled = false) => new()
    {
        AllowStraightLineFallback = true,
        Surge = new SurgeOptions { Enabled = surgeEnabled },
        Promos = [],
    };

    public static PricingPolicy Policy(int surgeBps = 0, PricingOptions? options = null)
    {
        var opts = options ?? Options();
        opts.Validate();
        return opts.CreatePolicy(surgeBps);
    }

    public static PricingResult Price(
        string serviceTier,
        double? distanceMeters = null,
        double? durationSeconds = null,
        DateTime? at = null,
        PromoDefinition? promo = null,
        long tollMinor = 0,
        long parkingMinor = 0,
        int waitingMinutes = 0,
        int surgeBps = 0,
        PricingOptions? options = null,
        MembershipBenefit? membership = null) =>
        PricingEngine.Calculate(
            Policy(surgeBps, options),
            new PricingInputs(
                serviceTier,
                distanceMeters ?? FixtureDistanceMeters,
                durationSeconds ?? FixtureDurationSeconds,
                at ?? At,
                tollMinor,
                parkingMinor,
                waitingMinutes,
                promo,
                membership?.Tier ?? MembershipTier.Bronze,
                membership?.DiscountBps ?? 0,
                membership?.MaxDiscountMinor ?? 0));

    public static FareSnapshot Fare(
        string serviceTier = TripServiceTier.Motorbike,
        DateTime? at = null,
        MembershipBenefit? membership = null)
    {
        var pricing = Price(serviceTier, at: at, membership: membership);
        return FareSnapshot.FromPricing(pricing, at ?? At) with
        {
            DistanceSource = FareSnapshot.DistanceSourceStraightLine,
            RouteHash = RouteMetrics.ComputeRouteHash(
                Pickup, Dropoff, serviceTier, pricing.DistanceMeters,
                FareSnapshot.DistanceSourceStraightLine),
        };
    }
}
