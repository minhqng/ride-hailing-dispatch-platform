namespace Trip.Domain.Membership;

// Rider membership tiers are server-owned vocabulary. Clients never send a
// tier; the authenticated subject is resolved against Trip-owned stats and
// deployment configuration.
public static class MembershipTier
{
    public const string Bronze = "BRONZE";
    public const string Silver = "SILVER";
    public const string Gold = "GOLD";
    public const string Platinum = "PLATINUM";

    public static readonly string[] Ordered = [Bronze, Silver, Gold, Platinum];

    public static bool TryNormalize(string? value, out string normalized)
    {
        normalized = string.Empty;
        if (string.IsNullOrWhiteSpace(value)) return false;
        var candidate = value.Trim().ToUpperInvariant();
        if (!Ordered.Contains(candidate, StringComparer.Ordinal)) return false;
        normalized = candidate;
        return true;
    }

    public static int Rank(string tier)
    {
        var index = Array.IndexOf(Ordered, tier);
        return index < 0 ? 0 : index;
    }
}

public sealed record MembershipStats(
    int CompletedTrips,
    long SpendMinor,
    DateTime From,
    DateTime To,
    int WindowDays);

public sealed record MembershipTierThreshold(string Tier, int Trips, long SpendMinor);

public sealed record MembershipProgress(
    string NextTier,
    int TripsRequired,
    long SpendRequiredMinor,
    int TripsRemaining,
    long SpendRemainingMinor,
    double TripsProgressPercent,
    double SpendProgressPercent,
    double OverallProgressPercent);

public sealed record MembershipEvaluation(string Tier, MembershipProgress? Progress);

public sealed record MembershipBenefit(string Tier, int DiscountBps, long MaxDiscountMinor)
{
    public static MembershipBenefit Bronze { get; } = new(MembershipTier.Bronze, 0, 0);

    public int DiscountPercent => DiscountBps / 100;
}

// Pure tier calculation. Config default is OR (either trips or spend reaches
// the threshold); RequireBothThresholds can demand both. Progress is exposed
// for the next higher tier and is null at PLATINUM.
public static class MembershipPolicy
{
    public static MembershipEvaluation Evaluate(
        MembershipStats stats,
        IReadOnlyList<MembershipTierThreshold> thresholds,
        bool requireBothThresholds,
        string? overrideTier)
    {
        var hasOverride = MembershipTier.TryNormalize(overrideTier, out var forced);
        var tier = hasOverride ? forced : MembershipTier.Bronze;

        if (!hasOverride)
        {
            foreach (var threshold in thresholds
                .OrderBy(t => MembershipTier.Rank(t.Tier)))
            {
                var qualifies = requireBothThresholds
                    ? stats.CompletedTrips >= threshold.Trips && stats.SpendMinor >= threshold.SpendMinor
                    : stats.CompletedTrips >= threshold.Trips || stats.SpendMinor >= threshold.SpendMinor;
                if (qualifies) tier = threshold.Tier;
            }
        }

        var next = NextThreshold(tier, thresholds);
        if (next is null) return new MembershipEvaluation(tier, null);

        var tripPercent = next.Trips <= 0
            ? 100
            : Math.Min(100, stats.CompletedTrips * 100.0 / next.Trips);
        var spendPercent = next.SpendMinor <= 0
            ? 100
            : Math.Min(100, stats.SpendMinor * 100.0 / next.SpendMinor);
        var overall = requireBothThresholds
            ? Math.Min(tripPercent, spendPercent)
            : Math.Max(tripPercent, spendPercent);

        return new MembershipEvaluation(tier, new MembershipProgress(
            next.Tier,
            next.Trips,
            next.SpendMinor,
            Math.Max(0, next.Trips - stats.CompletedTrips),
            Math.Max(0, next.SpendMinor - stats.SpendMinor),
            Math.Round(tripPercent, 1),
            Math.Round(spendPercent, 1),
            Math.Round(overall, 1)));
    }

    public static MembershipBenefit Benefit(
        string tier,
        IReadOnlyDictionary<string, decimal> discounts,
        long maxDiscountMinor)
    {
        var normalized = MembershipTier.TryNormalize(tier, out var parsed)
            ? parsed
            : MembershipTier.Bronze;
        var rate = discounts.TryGetValue(normalized, out var configured)
            ? configured
            : 0m;
        var bps = (int)Math.Round(Math.Clamp(rate, 0m, 1m) * 10_000m,
            MidpointRounding.AwayFromZero);
        return new MembershipBenefit(normalized, bps, Math.Max(0, maxDiscountMinor));
    }

    private static MembershipTierThreshold? NextThreshold(
        string tier, IReadOnlyList<MembershipTierThreshold> thresholds)
    {
        var rank = MembershipTier.Rank(tier);
        return thresholds
            .Where(t => MembershipTier.Rank(t.Tier) > rank)
            .OrderBy(t => MembershipTier.Rank(t.Tier))
            .FirstOrDefault();
    }
}
