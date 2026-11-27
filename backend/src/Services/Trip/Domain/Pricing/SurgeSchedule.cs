namespace Trip.Domain.Pricing;

// Deterministic HANOI local-time surge buckets. Vietnam has no DST, so the
// conversion is a fixed +07:00 offset rather than a host-timezone lookup.
// There is no demand signal, client multiplier or shared mutable state.
public sealed record SurgeSchedule(
    bool Enabled,
    int StartHourLocal,
    int EndHourLocalExclusive,
    int SurgeBps,
    int MaxSurgeBps)
{
    public const int HanoiUtcOffsetHours = 7;

    public static SurgeSchedule Disabled { get; } =
        new(false, 17, 20, 0, 0);

    public int ResolveBps(DateTime nowUtc)
    {
        if (!Enabled || SurgeBps <= 0) return 0;

        var local = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc)
            .AddHours(HanoiUtcOffsetHours);
        var hour = local.Hour;
        var inWindow = StartHourLocal <= EndHourLocalExclusive
            ? hour >= StartHourLocal && hour < EndHourLocalExclusive
            : hour >= StartHourLocal || hour < EndHourLocalExclusive;

        if (!inWindow) return 0;
        return Math.Min(SurgeBps, Math.Max(0, MaxSurgeBps));
    }
}
