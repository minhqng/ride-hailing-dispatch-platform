namespace RideHailing.Security;

/// <summary>
/// C-owned, storage-neutral attempt policy for A's current-assignment
/// PickupChallenge. A remains the owner of challenge identity, verifier and
/// lifecycle; this type only bounds wrong attempts and lockout duration.
/// </summary>
public sealed record PickupPinAttemptState(
    int FailedAttempts = 0,
    DateTimeOffset? WindowStartedAt = null,
    DateTimeOffset? LockedUntil = null)
{
    public bool IsLocked(DateTimeOffset now) => LockedUntil is { } until && until > now;
}

public sealed record PickupPinAttemptDecision(
    bool Allowed,
    int RemainingAttempts,
    TimeSpan? RetryAfter,
    PickupPinAttemptState State);

public sealed class PickupPinAttemptPolicy
{
    public static PickupPinAttemptPolicy Default { get; } = new();

    public PickupPinAttemptPolicy(int maxAttempts = 5, TimeSpan? attemptWindow = null, TimeSpan? lockout = null)
    {
        if (maxAttempts is < 1 or > 10)
            throw new ArgumentOutOfRangeException(nameof(maxAttempts), "PIN attempts must be between 1 and 10.");
        AttemptWindow = attemptWindow ?? TimeSpan.FromMinutes(15);
        Lockout = lockout ?? TimeSpan.FromMinutes(15);
        if (AttemptWindow < TimeSpan.FromSeconds(1) || AttemptWindow > TimeSpan.FromDays(1))
            throw new ArgumentOutOfRangeException(nameof(attemptWindow), "Attempt window must be between 1 second and 1 day.");
        if (Lockout < TimeSpan.FromSeconds(1) || Lockout > TimeSpan.FromDays(1))
            throw new ArgumentOutOfRangeException(nameof(lockout), "Lockout must be between 1 second and 1 day.");
        MaxAttempts = maxAttempts;
    }

    public int MaxAttempts { get; }
    public TimeSpan AttemptWindow { get; }
    public TimeSpan Lockout { get; }

    public PickupPinAttemptDecision Evaluate(PickupPinAttemptState? state, DateTimeOffset now)
    {
        var current = Normalize(state ?? new(), now);
        if (current.IsLocked(now))
            return new(false, 0, current.LockedUntil!.Value - now, current);

        // Defensive: a persisted terminal count without a timestamp must not
        // silently reopen the challenge.
        if (current.FailedAttempts >= MaxAttempts)
        {
            var locked = current with { LockedUntil = now + Lockout };
            return new(false, 0, Lockout, locked);
        }

        return new(true, MaxAttempts - current.FailedAttempts, null, current);
    }

    public PickupPinAttemptState RecordFailure(PickupPinAttemptState? state, DateTimeOffset now)
    {
        var current = Normalize(state ?? new(), now);
        if (current.IsLocked(now)) return current;

        var failures = current.FailedAttempts + 1;
        return current with
        {
            FailedAttempts = failures,
            WindowStartedAt = current.WindowStartedAt ?? now,
            LockedUntil = failures >= MaxAttempts ? now + Lockout : null
        };
    }

    public PickupPinAttemptState RecordSuccess(DateTimeOffset now) => new(0, now, null);

    private PickupPinAttemptState Normalize(PickupPinAttemptState state, DateTimeOffset now)
    {
        if (state.FailedAttempts < 0)
            throw new ArgumentOutOfRangeException(nameof(state), "Failed attempt count cannot be negative.");

        if (state.LockedUntil is { } lockedUntil && lockedUntil <= now)
            return new(0, now, null);

        if (state.WindowStartedAt is { } started && now - started >= AttemptWindow)
            return new(0, now, null);

        return state;
    }
}
