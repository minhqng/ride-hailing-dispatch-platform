using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Domain;

// Quote-lock redemption proofs: owner/expiry/tier/payment/promo/route/version
// and amount consistency. No DB/web is required.
public sealed class QuoteLockPolicyTests
{
    private static readonly DateTime Now = PricingTestData.At.AddMinutes(1);
    private const string Rider = "rider-lock";

    private static RouteMetrics StraightRoute(
        string tier, GeoPoint? dropoff = null)
    {
        var target = dropoff ?? PricingTestData.Dropoff;
        var distance = GeoMath.HaversineMeters(
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            target.Latitude, target.Longitude);
        var duration = distance / 1000.0 / 25.0 * 3600.0;
        return new RouteMetrics(
            distance, duration, RouteMetrics.SourceStraightLine,
            RouteMetrics.ComputeRouteHash(
                PricingTestData.Pickup, target, tier, distance,
                RouteMetrics.SourceStraightLine),
            "haversine");
    }

    private static (TripQuote Quote, RouteMetrics Route) Build(
        string tier = TripServiceTier.Car,
        string payment = TripPaymentMethod.Card,
        string? promo = null,
        DateTime? createdAt = null)
    {
        Assert.True(RideQuotePolicy.TryCreate(
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            createdAt ?? PricingTestData.At, tier, payment,
            out var quote, out var error));
        Assert.Null(error);

        if (promo is not null)
        {
            quote = quote with { PromoCode = promo };
        }

        var route = StraightRoute(tier);
        var row = TripQuote.Create(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            tier, payment, quote.Fare.FrozenAt);
        return (row, route);
    }

    private static bool Validate(
        TripQuote quote, RouteMetrics route, string tier = TripServiceTier.Car,
        string payment = TripPaymentMethod.Card, string? promo = null,
        DateTime? at = null, string version = "p1-v1") =>
        QuoteLockPolicy.TryValidate(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            tier, payment, promo, route, at ?? Now, version, out _, out _);

    [Fact]
    public void ValidLockedQuote_Passes()
    {
        var (quote, route) = Build();
        Assert.True(Validate(quote, route));
    }

    [Fact]
    public void LockedQuote_WithMembershipDiscount_Passes()
    {
        var fare = PricingTestData.Fare(
            TripServiceTier.Car,
            membership: new global::Trip.Domain.Membership.MembershipBenefit(
                global::Trip.Domain.Membership.MembershipTier.Gold, 500, 50_000));
        var route = StraightRoute(TripServiceTier.Car);
        var quote = new RideQuote(
            Guid.NewGuid(), fare, route.DistanceMeters / 1000.0, 18,
            Now.AddMinutes(4), RideQuotePolicy.QuoteVersion)
        {
            ServiceTier = TripServiceTier.Car,
            PaymentMethod = TripPaymentMethod.Card,
            RouteHash = route.RouteHash,
            DistanceSource = route.Source,
        };
        var row = TripQuote.Create(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Car, TripPaymentMethod.Card, quote.Fare.FrozenAt);

        Assert.True(Validate(row, route));
        Assert.Equal("GOLD", row.MembershipTier);
    }

    [Fact]
    public void ExpiredQuote_IsRejectedWithQuoteExpired()
    {
        var (quote, route) = Build();
        Assert.False(QuoteLockPolicy.TryValidate(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Car, TripPaymentMethod.Card, null, route,
            quote.ExpiresAt, "p1-v1", out var code, out _));
        Assert.Equal(QuoteLockPolicy.QuoteExpired, code);
    }

    [Fact]
    public void TierOrPaymentMismatch_IsQuoteInvalid()
    {
        var (quote, route) = Build();
        Assert.False(Validate(quote, route, tier: TripServiceTier.LargeCar));
        Assert.False(Validate(quote, route, payment: TripPaymentMethod.Cash));
    }

    [Fact]
    public void PromoMismatch_IsQuoteInvalid()
    {
        var (quote, route) = Build();
        Assert.False(Validate(quote, route, promo: "TOI10"));
    }

    [Fact]
    public void DifferentRoute_IsQuoteInvalid()
    {
        var (quote, _) = Build();
        var differentRoute = StraightRoute(TripServiceTier.Car, new GeoPoint(11.0, 106.700));

        Assert.False(Validate(quote, differentRoute));
    }

    [Fact]
    public void UnknownPriceVersion_IsQuoteInvalid()
    {
        var (quote, route) = Build();
        Assert.False(Validate(quote, route, version: "p0-v1"));
    }

    [Fact]
    public void LegacyAdvisoryQuote_IsNotRedeemable()
    {
        var legacy = TripQuote.Create(
            Guid.NewGuid(), Rider,
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            TripServiceTier.Car, TripPaymentMethod.Card,
            131_153, "VND", "p1-v1", 7.2, 18,
            Now, Now.AddMinutes(4));
        var route = StraightRoute(TripServiceTier.Car);

        Assert.False(Validate(legacy, route));
    }

    [Fact]
    public void InconsistentAmount_IsQuoteInvalid()
    {
        var (quote, route) = Build();
        var tampered = TripQuote.Create(
            Guid.NewGuid(), Rider,
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            TripServiceTier.Car, TripPaymentMethod.Card,
            new FareSnapshot(1, "VND", "p1-v1", Now)
            {
                DistanceMeters = 7169.9,
                BaseMinor = 25_000,
                DistanceMinor = 92_549,
                TimeMinor = 8_604,
                BookingMinor = 5_000,
                SubtotalMinor = 131_153,
                TaxMinor = 9_715,
                TaxMode = FareSnapshot.TaxModeIncluded,
                CommissionMinor = 26_231,
                DriverNetMinor = 104_922,
            },
            route.RouteHash, route.Source, Now, Now.AddMinutes(4));

        Assert.False(Validate(tampered, route));
    }
}
