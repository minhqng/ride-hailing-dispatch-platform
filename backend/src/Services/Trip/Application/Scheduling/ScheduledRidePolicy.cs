namespace Trip.Application.Scheduling;

// Pure validation/limits for scheduled rides. Kept separately testable so the
// API boundary and the background worker share one vocabulary.
public static class ScheduledRidePolicy
{
    public static readonly TimeSpan MinimumLeadTime = TimeSpan.FromMinutes(5);
    public static readonly TimeSpan MaximumLeadTime = TimeSpan.FromHours(24);

    public const int ListLimit = 20;

    // A claimed row is retried only after this lease expires, so a worker crash
    // cannot stampede the same row before another instance has a chance.
    public static readonly TimeSpan ClaimLease = TimeSpan.FromSeconds(30);

    // Attempts are consumed at claim time. Three failed claims become FAILED.
    public const int MaxAttempts = 3;

    public const int MaxPromoCodeLength = 32;
    public const int MaxErrorLength = 512;

    public static bool TryNormalizeScheduledAt(
        DateTime? requested, DateTime nowUtc, out DateTime scheduledAt, out string? error)
    {
        scheduledAt = default;
        error = null;

        if (requested is null)
        {
            error = "scheduledAt is required.";
            return false;
        }

        var value = requested.Value;
        scheduledAt = value.Kind switch
        {
            DateTimeKind.Local => value.ToUniversalTime(),
            DateTimeKind.Unspecified => DateTime.SpecifyKind(value, DateTimeKind.Utc),
            _ => value,
        };

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        if (scheduledAt < now + MinimumLeadTime)
        {
            error = "scheduledAt must be at least 5 minutes in the future.";
            return false;
        }

        if (scheduledAt > now + MaximumLeadTime)
        {
            error = "scheduledAt must be at most 24 hours in the future.";
            return false;
        }

        return true;
    }
}
