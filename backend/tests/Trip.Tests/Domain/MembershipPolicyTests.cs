using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Domain.Pricing;

namespace Trip.Tests.Domain;

public sealed class MembershipPolicyTests
{
    private static readonly DateTime Now = PricingTestData.At;

    private static MembershipOptions Options(bool requireBoth = false) => new()
    {
        RequireBothThresholds = requireBoth,
        Overrides = new Dictionary<string, string>(StringComparer.Ordinal)
        {
            ["rider-demo"] = MembershipTier.Gold,
        },
    };

    private static MembershipEvaluation Evaluate(
        int trips, long spend, bool requireBoth = false) =>
        MembershipPolicy.Evaluate(
            new MembershipStats(trips, spend, Now.AddDays(-30), Now, 30),
            Options(requireBoth).Thresholds(),
            requireBoth,
            overrideTier: null);

    [Theory]
    [InlineData(4, 0, MembershipTier.Bronze)]
    [InlineData(5, 0, MembershipTier.Silver)]
    [InlineData(0, 1_000_000, MembershipTier.Silver)]
    [InlineData(20, 0, MembershipTier.Gold)]
    [InlineData(0, 5_000_000, MembershipTier.Gold)]
    [InlineData(50, 0, MembershipTier.Platinum)]
    [InlineData(0, 15_000_000, MembershipTier.Platinum)]
    public void DefaultThresholds_AreEitherMetric(int trips, long spend, string expected)
    {
        Assert.Equal(expected, Evaluate(trips, spend).Tier);
    }

    [Fact]
    public void RequireBoth_NeedsTripsAndSpend()
    {
        Assert.Equal(MembershipTier.Bronze, Evaluate(20, 0, requireBoth: true).Tier);
        Assert.Equal(MembershipTier.Bronze, Evaluate(0, 5_000_000, requireBoth: true).Tier);
        Assert.Equal(MembershipTier.Gold, Evaluate(20, 5_000_000, requireBoth: true).Tier);
    }

    [Fact]
    public void Progress_IsToNextTier()
    {
        var evaluation = Evaluate(4, 400_000);

        Assert.Equal(MembershipTier.Bronze, evaluation.Tier);
        var progress = evaluation.Progress!;
        Assert.Equal(MembershipTier.Silver, progress.NextTier);
        Assert.Equal(1, progress.TripsRemaining);
        Assert.Equal(600_000, progress.SpendRemainingMinor);
        Assert.Equal(80.0, progress.TripsProgressPercent);
        Assert.Equal(40.0, progress.SpendProgressPercent);
        Assert.Equal(80.0, progress.OverallProgressPercent);
    }

    [Fact]
    public void Platinum_HasNoProgress()
    {
        var evaluation = Evaluate(50, 15_000_000);
        Assert.Equal(MembershipTier.Platinum, evaluation.Tier);
        Assert.Null(evaluation.Progress);
    }

    [Fact]
    public void Override_ForcesTierAndKeepsNextProgress()
    {
        var evaluation = MembershipPolicy.Evaluate(
            new MembershipStats(0, 0, Now.AddDays(-30), Now, 30),
            Options().Thresholds(), requireBothThresholds: false,
            overrideTier: MembershipTier.Gold);

        Assert.Equal(MembershipTier.Gold, evaluation.Tier);
        Assert.Equal(MembershipTier.Platinum, evaluation.Progress!.NextTier);

        var forcedBronze = MembershipPolicy.Evaluate(
            new MembershipStats(50, 15_000_000, Now.AddDays(-30), Now, 30),
            Options().Thresholds(), requireBothThresholds: false,
            overrideTier: MembershipTier.Bronze);
        Assert.Equal(MembershipTier.Bronze, forcedBronze.Tier);
    }

    [Theory]
    [InlineData(MembershipTier.Bronze, 0, 0)]
    [InlineData(MembershipTier.Silver, 300, 3)]
    [InlineData(MembershipTier.Gold, 500, 5)]
    [InlineData(MembershipTier.Platinum, 800, 8)]
    public void Benefits_ComeFromConfig(string tier, int bps, int percent)
    {
        var benefit = Options().BenefitFor(tier);
        Assert.Equal(tier, benefit.Tier);
        Assert.Equal(bps, benefit.DiscountBps);
        Assert.Equal(percent, benefit.DiscountPercent);
        Assert.Equal(50_000, benefit.MaxDiscountMinor);
    }

    [Fact]
    public void DemoOverride_IsConfigOwned()
    {
        var options = Options();
        Assert.Equal(MembershipTier.Gold, options.OverrideFor("rider-demo"));
        Assert.Null(options.OverrideFor("another-rider"));
    }

    [Fact]
    public void Options_RejectDuplicateTiersAndBadDiscounts()
    {
        var duplicate = Options();
        duplicate.Tiers =
        [
            new() { Tier = MembershipTier.Silver, Trips = 5, SpendMinor = 1 },
            new() { Tier = MembershipTier.Silver, Trips = 6, SpendMinor = 2 },
        ];
        Assert.Throws<InvalidOperationException>(() => duplicate.Validate());

        var bad = Options();
        bad.Discounts[MembershipTier.Gold] = 0.5m;
        bad.Validate(); // 50% is still a legal configured rate; cap applies.
        bad.Discounts[MembershipTier.Gold] = 1.5m;
        Assert.Throws<InvalidOperationException>(() => bad.Validate());
    }
}

public sealed class MembershipPricingTests
{
    private static MembershipBenefit Gold =>
        new(MembershipTier.Gold, 500, 50_000);

    [Fact]
    public void GoldDiscount_IsAppliedToCarFare()
    {
        var result = PricingTestData.Price(TripServiceTier.Car, membership: Gold);

        Assert.Equal(MembershipTier.Gold, result.MembershipTier);
        Assert.Equal(6_558, result.MembershipDiscountMinor);
        Assert.Equal(124_595, result.TotalMinor);
        result.ValidateAdditive();
    }

    [Fact]
    public void MembershipCap_IsApplied()
    {
        var capped = new MembershipBenefit(MembershipTier.Platinum, 800, 1_000);
        var result = PricingTestData.Price(TripServiceTier.Car, membership: capped);

        Assert.Equal(1_000, result.MembershipDiscountMinor);
        Assert.Equal(130_153, result.TotalMinor);
    }

    [Fact]
    public void MembershipDiscount_IsAfterPromo_AndBeforeMinimumFare()
    {
        var promo = new PromoDefinition(
            "TOI10", 10, 0, 0, 0, PricingTestData.At.AddDays(-1), PricingTestData.At.AddDays(1));
        var withPromo = PricingTestData.Price(
            TripServiceTier.Car, promo: promo, membership: Gold);

        // 131,153 - 13,115 promo = 118,038; 5% = 5,902.
        Assert.Equal(13_115, withPromo.PromoDiscountMinor);
        Assert.Equal(5_902, withPromo.MembershipDiscountMinor);
        Assert.Equal(112_136, withPromo.TotalMinor);

        var minimum = PricingTestData.Price(
            TripServiceTier.Motorbike, distanceMeters: 0, durationSeconds: 0,
            membership: Gold);
        Assert.Equal(700, minimum.MembershipDiscountMinor);
        Assert.Equal(6_700, minimum.MinFareAdjustmentMinor);
        Assert.Equal(20_000, minimum.TotalMinor);
    }

    [Fact]
    public void Snapshot_PersistsMembershipBreakdown()
    {
        var fare = PricingTestData.Fare(TripServiceTier.Car, membership: Gold);

        Assert.Equal(MembershipTier.Gold, fare.MembershipTier);
        Assert.Equal(6_558, fare.MembershipDiscountMinor);
        Assert.Equal(124_595, fare.AmountMinor);
        fare.ValidateBreakdown();
    }
}
