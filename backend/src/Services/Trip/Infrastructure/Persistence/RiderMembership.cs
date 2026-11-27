using Trip.Domain.Membership;

namespace Trip.Infrastructure.Persistence;

// Trip-owned rider membership row. Tier is derived from completed+paid Trip
// stats or forced by deployment configuration (demo override); stats are not
// duplicated here. One row per authenticated Rider subject.
public sealed class RiderMembership
{
    public string RiderId { get; private set; } = string.Empty;

    public string Tier { get; private set; } = MembershipTier.Bronze;

    public bool IsOverride { get; private set; }

    public string? OverrideReason { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    private RiderMembership()
    {
    }

    internal static RiderMembership Create(
        string riderId, string tier, bool isOverride, DateTime nowUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        var row = new RiderMembership
        {
            RiderId = riderId,
            CreatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
        };
        row.Apply(tier, isOverride, nowUtc);
        return row;
    }

    internal void Apply(string tier, bool isOverride, DateTime nowUtc)
    {
        if (!MembershipTier.TryNormalize(tier, out var normalized))
            throw new ArgumentException("Membership tier is invalid.", nameof(tier));
        Tier = normalized;
        IsOverride = isOverride;
        OverrideReason = isOverride ? "CONFIG_OVERRIDE" : null;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
    }
}
