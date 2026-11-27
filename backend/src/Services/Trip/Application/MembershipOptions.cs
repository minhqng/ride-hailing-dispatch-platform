using Trip.Domain.Membership;

namespace Trip.Application;

// Deployment-owned membership thresholds/benefits. The demo override is
// configuration, not a client field; no endpoint accepts a rider-specified
// tier. Default thresholds are OR-qualified (see RequireBothThresholds).
public sealed class MembershipOptions
{
    public const string SectionName = "Membership";

    public int WindowDays { get; set; } = 30;

    public bool RequireBothThresholds { get; set; }

    public long MaxDiscountMinor { get; set; } = 50_000;

    public List<MembershipTierOptions> Tiers { get; set; } = [];

    private static IReadOnlyList<MembershipTierOptions> DefaultTiers { get; } =
    [
        new() { Tier = MembershipTier.Silver, Trips = 5, SpendMinor = 1_000_000 },
        new() { Tier = MembershipTier.Gold, Trips = 20, SpendMinor = 5_000_000 },
        new() { Tier = MembershipTier.Platinum, Trips = 50, SpendMinor = 15_000_000 },
    ];

    public Dictionary<string, decimal> Discounts { get; set; } = new(StringComparer.OrdinalIgnoreCase)
    {
        [MembershipTier.Bronze] = 0m,
        [MembershipTier.Silver] = 0.03m,
        [MembershipTier.Gold] = 0.05m,
        [MembershipTier.Platinum] = 0.08m,
    };

    // Demo seed/override by authenticated subject. "rider-demo" -> GOLD in
    // appsettings for the 9am demo; never accepted from HTTP input.
    public Dictionary<string, string> Overrides { get; set; } =
        new(StringComparer.Ordinal);

    public void Validate()
    {
        if (WindowDays is < 1 or > 365)
            throw new InvalidOperationException("Membership:WindowDays must be 1..365.");
        if (MaxDiscountMinor < 0)
            throw new InvalidOperationException("Membership:MaxDiscountMinor must not be negative.");
        if (Tiers.Count == 0 && DefaultTiers.Count == 0)
            throw new InvalidOperationException("Membership:Tiers must not be empty.");

        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var tier in Tiers.Count == 0 ? DefaultTiers : Tiers)
        {
            if (!MembershipTier.TryNormalize(tier.Tier, out var normalized) ||
                normalized == MembershipTier.Bronze)
                throw new InvalidOperationException(
                    $"Membership tier '{tier.Tier}' is invalid (thresholds only for SILVER+).");
            if (!seen.Add(normalized))
                throw new InvalidOperationException($"Duplicate membership tier '{normalized}'.");
            if (tier.Trips < 0 || tier.SpendMinor < 0)
                throw new InvalidOperationException("Membership thresholds must not be negative.");
        }

        foreach (var (tier, rate) in Discounts)
        {
            if (!MembershipTier.TryNormalize(tier, out _))
                throw new InvalidOperationException($"Membership discount tier '{tier}' is invalid.");
            if (rate is < 0m or > 1m)
                throw new InvalidOperationException($"Membership discount for '{tier}' must be 0..1.");
        }

        foreach (var (riderId, tier) in Overrides)
        {
            if (string.IsNullOrWhiteSpace(riderId) || riderId.Length > 128)
                throw new InvalidOperationException("Membership override rider id is invalid.");
            if (!MembershipTier.TryNormalize(tier, out _))
                throw new InvalidOperationException(
                    $"Membership override for '{riderId}' has an invalid tier.");
        }
    }

    public IReadOnlyList<MembershipTierThreshold> Thresholds() =>
        (Tiers.Count == 0 ? DefaultTiers : Tiers)
        .Select(t => new MembershipTierThreshold(
            MembershipTier.TryNormalize(t.Tier, out var normalized) ? normalized : t.Tier,
            t.Trips, t.SpendMinor)).ToList();

    public MembershipBenefit BenefitFor(string tier) =>
        MembershipPolicy.Benefit(tier, Discounts, MaxDiscountMinor);

    public string? OverrideFor(string riderId) =>
        Overrides.TryGetValue(riderId, out var tier) ? tier : null;
}

public sealed class MembershipTierOptions
{
    public string Tier { get; set; } = string.Empty;

    public int Trips { get; set; }

    public long SpendMinor { get; set; }
}
