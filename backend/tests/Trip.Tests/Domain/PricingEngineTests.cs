using Trip.Domain;
using Trip.Domain.Pricing;

namespace Trip.Tests.Domain;

// Pure p1-v1 pricing proofs: versioned table, single half-away rounding rule,
// minimum fare, additive breakdown, surge cap, promo caps and tax/commission.
public sealed class PricingEngineTests
{
    private static readonly DateTime At = PricingTestData.At;
    private const string Motorbike = TripServiceTier.Motorbike;
    private const string Car = TripServiceTier.Car;
    private const string LargeCar = TripServiceTier.LargeCar;

    [Theory]
    [InlineData(Motorbike, 12_000, 10_000, 300, 2_000, 20_000)]
    [InlineData(Car, 25_000, 15_000, 500, 5_000, 55_000)]
    [InlineData(LargeCar, 35_000, 20_000, 700, 5_000, 85_000)]
    public void Table_HanoiP1V1_HasDocumentedTierValues(
        string tier, long baseMinor, long perKm, long perMinute, long booking, long minimum)
    {
        var pricing = PricingTable.HanoiP1V1.Tier(tier);

        Assert.Equal("p1-v1", PricingTable.HanoiP1V1.Version);
        Assert.Equal("HANOI", PricingTable.HanoiP1V1.Region);
        Assert.Equal("VND", PricingTable.HanoiP1V1.Currency);
        Assert.Equal(baseMinor, pricing.BaseMinor);
        Assert.Equal(perKm, pricing.PerKilometerMinor);
        Assert.Equal(perMinute, pricing.PerMinuteMinor);
        Assert.Equal(booking, pricing.BookingMinor);
        Assert.Equal(minimum, pricing.MinimumFareMinor);
        Assert.Equal(1.0, pricing.IncludedKilometers);
    }

    [Fact]
    public void FixtureRoute_ProducesGoldenP1Amounts()
    {
        Assert.Equal(80_861, PricingTestData.Price(Motorbike).TotalMinor);
        Assert.Equal(131_153, PricingTestData.Price(Car).TotalMinor);
        Assert.Equal(175_444, PricingTestData.Price(LargeCar).TotalMinor);
    }

    [Fact]
    public void Breakdown_IsAdditive_WithAllEngineInputs()
    {
        var result = PricingTestData.Price(
            Car, tollMinor: 10_000, parkingMinor: 5_000, waitingMinutes: 3);

        Assert.Equal(10_000, result.TollMinor);
        Assert.Equal(5_000, result.ParkingMinor);
        Assert.Equal(6_000, result.WaitingMinor);
        result.ValidateAdditive();
        Assert.Equal(
            result.BaseMinor + result.DistanceMinor + result.TimeMinor +
            result.BookingMinor + result.TollMinor + result.ParkingMinor +
            result.WaitingMinor + result.MinFareAdjustmentMinor +
            result.SurgeMinor - result.PromoDiscountMinor - result.MembershipDiscountMinor +
            (result.TaxInclusion == TaxInclusion.Excluded ? result.TaxMinor : 0),
            result.TotalMinor);
    }

    [Fact]
    public void ZeroDistance_AppliesMinimumFareAdjustment()
    {
        var result = PricingTestData.Price(Motorbike, distanceMeters: 0, durationSeconds: 0);

        Assert.Equal(14_000, result.SubtotalMinor);
        Assert.Equal(6_000, result.MinFareAdjustmentMinor);
        Assert.Equal(20_000, result.TotalMinor);
    }

    [Fact]
    public void Distance_RoundsHalfAwayFromZero_ToWholeDong()
    {
        // 1.00005 km = 1 km included + 0.00005 km * 10,000 = 0.5 dong -> 1.
        var result = PricingTestData.Price(
            Motorbike, distanceMeters: 1000.05, durationSeconds: 0);

        Assert.Equal(1, result.DistanceMinor);
        Assert.Equal(14_001, result.SubtotalMinor);
    }

    [Fact]
    public void Time_ChargesPerMinute()
    {
        var result = PricingTestData.Price(Motorbike, distanceMeters: 0, durationSeconds: 600);

        Assert.Equal(3_000, result.TimeMinor);
    }

    [Fact]
    public void Surge_IsDeterministicWindowAndCapped()
    {
        var options = PricingTestData.Options(surgeEnabled: true);
        options.Surge.Bps = 2_000;
        options.Surge.MaxBps = 1_500;
        var policy = options.CreatePolicy(
            new SurgeSchedule(true, 17, 20, 2_000, 1_500)
                .ResolveBps(new DateTime(2026, 11, 27, 10, 0, 0, DateTimeKind.Utc)));

        var inWindow = PricingEngine.Calculate(policy, new PricingInputs(
            Motorbike, PricingTestData.FixtureDistanceMeters,
            PricingTestData.FixtureDurationSeconds,
            new DateTime(2026, 11, 27, 10, 0, 0, DateTimeKind.Utc)));

        Assert.Equal(1_500, inWindow.SurgeBps);
        Assert.True(inWindow.SurgeMinor > 0);
        Assert.Equal(1.15m, inWindow.SurgeMultiplier);

        var outside = new SurgeSchedule(true, 17, 20, 2_000, 1_500)
            .ResolveBps(new DateTime(2026, 11, 27, 9, 0, 0, DateTimeKind.Utc));
        Assert.Equal(0, outside);
    }

    [Fact]
    public void Surge_Disabled_IsZero()
    {
        var bps = SurgeSchedule.Disabled.ResolveBps(At.AddHours(10));
        Assert.Equal(0, bps);
    }

    [Fact]
    public void Promo_PercentIsCappedAndCaseInsensitive()
    {
        var promo = new PromoDefinition(
            "TOI10", Percent: 10, FixedMinor: 0, MaxDiscountMinor: 5_000,
            MinSubtotalMinor: 0, At.AddDays(-1), At.AddDays(1));

        var result = PricingTestData.Price(Motorbike, promo: promo);

        Assert.True(result.PromoApplied);
        Assert.Equal("TOI10", result.PromoCode);
        Assert.Equal(5_000, result.PromoDiscountMinor);
        result.ValidateAdditive();
    }

    [Fact]
    public void Promo_BelowMinimumSubtotal_IsNotApplied()
    {
        var promo = new PromoDefinition(
            "BIG", Percent: 10, FixedMinor: 0, MaxDiscountMinor: 50_000,
            MinSubtotalMinor: 500_000, At.AddDays(-1), At.AddDays(1));

        var result = PricingTestData.Price(Motorbike, promo: promo);

        Assert.False(result.PromoApplied);
        Assert.Equal(0, result.PromoDiscountMinor);
        Assert.Null(result.PromoCode);
    }

    [Fact]
    public void Promo_FixedAmountAndWindow()
    {
        var promo = new PromoDefinition(
            "FIX20", Percent: 0, FixedMinor: 20_000, MaxDiscountMinor: 0,
            MinSubtotalMinor: 0, At.AddDays(-1), At.AddDays(1));
        var applied = PricingTestData.Price(Car, promo: promo);
        Assert.Equal(20_000, applied.PromoDiscountMinor);

        var expired = new PromoDefinition(
            "OLD", Percent: 10, FixedMinor: 0, MaxDiscountMinor: 0,
            MinSubtotalMinor: 0, At.AddDays(-3), At.AddDays(-2));
        var notApplied = PricingTestData.Price(Car, promo: expired);
        Assert.False(notApplied.PromoApplied);
    }

    [Fact]
    public void TaxIncluded_IsInformationalAndCommissionExcludesTax()
    {
        var result = PricingTestData.Price(Car);

        Assert.Equal(TaxInclusion.Included, result.TaxInclusion);
        Assert.Equal(9_715, result.TaxMinor);
        Assert.Equal(24_288, result.CommissionMinor);
        Assert.Equal(97_150, result.DriverNetMinor);
        Assert.Equal(result.TotalMinor - result.TaxMinor - result.CommissionMinor,
            result.DriverNetMinor);
    }

    [Fact]
    public void TaxExcluded_AddsTaxAndKeepsAdditiveTotal()
    {
        var options = PricingTestData.Options();
        options.Tax.Mode = "EXCLUDED";
        options.Tax.VatRate = 0.10m;
        options.Commission.Rate = 0.20m;

        var result = PricingTestData.Price(Car, options: options);

        Assert.Equal(TaxInclusion.Excluded, result.TaxInclusion);
        Assert.Equal(13_115, result.TaxMinor);
        Assert.Equal(144_268, result.TotalMinor);
        Assert.Equal(26_231, result.CommissionMinor);
        Assert.Equal(104_922, result.DriverNetMinor);
        Assert.Equal(result.TotalMinor - result.TaxMinor - result.CommissionMinor,
            result.DriverNetMinor);
        result.ValidateAdditive();
    }

    [Fact]
    public void FareSnapshot_FromPricing_IsValidatedAndLegacyFallbackIsExplicit()
    {
        var pricing = PricingTestData.Price(Car);
        var fare = FareSnapshot.FromPricing(pricing, At);

        Assert.True(fare.HasBreakdown);
        Assert.Equal(pricing.TotalMinor, fare.AmountMinor);
        Assert.Equal(pricing.BaseMinor, fare.BaseMinor);
        Assert.Equal(FareSnapshot.TaxModeIncluded, fare.TaxMode);
        Assert.Equal(pricing.EffectiveDriverNet(), fare.DriverNetMinor);

        var legacy = new FareSnapshot(101_000, "VND", "p0-v1", At);
        var view = legacy.BreakdownView();
        Assert.False(legacy.HasBreakdown);
        Assert.Equal(101_000, view.BaseMinor);
        Assert.Equal(101_000, view.TotalMinor);
        Assert.Equal(FareSnapshot.DistanceSourceLegacy, view.DistanceSource);
    }

    [Fact]
    public void CancellationPolicy_IsImplementedButNotWired()
    {
        var policy = PricingTestData.Policy();

        Assert.Equal(10_000, CancellationFeePolicy.CalculateFeeMinor(
            policy, CancellationActor.Rider, TimeSpan.FromMinutes(6), TimeSpan.FromMinutes(5)));
        Assert.Equal(0, CancellationFeePolicy.CalculateFeeMinor(
            policy, CancellationActor.Rider, TimeSpan.FromMinutes(5), TimeSpan.FromMinutes(5)));
        Assert.Equal(0, CancellationFeePolicy.CalculateFeeMinor(
            policy, CancellationActor.Driver, TimeSpan.FromMinutes(60), TimeSpan.FromMinutes(5)));
    }
}

internal static class PricingResultTestExtensions
{
    public static long EffectiveDriverNet(this PricingResult result) => result.DriverNetMinor;
}
