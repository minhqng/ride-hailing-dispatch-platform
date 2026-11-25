namespace Trip.Infrastructure.Persistence;

/// <summary>
/// Trip-owned pickup challenge row (A-W12). The clear PIN is never stored:
/// <see cref="PinProtected"/> is an ASP.NET Data Protection ciphertext used
/// only by the authenticated Rider PIN read and the Driver verification path.
/// The challenge is bound to the exact current assignment and expires.
/// </summary>
public sealed class TripPickupChallenge
{
    public const string Active = "ACTIVE";
    public const string Verified = "VERIFIED";
    public const string Revoked = "REVOKED";
    public const string Expired = "EXPIRED";

    public Guid ChallengeId { get; private set; }
    public Guid TripId { get; private set; }
    public int MatchingRound { get; private set; }
    public Guid ReservationId { get; private set; }
    public string DriverId { get; private set; } = string.Empty;
    public string PinProtected { get; private set; } = string.Empty;
    public string State { get; private set; } = Active;
    public int FailedAttempts { get; private set; }
    public DateTime? WindowStartedAt { get; private set; }
    public DateTime? LockedUntil { get; private set; }
    public DateTime ExpiresAt { get; private set; }
    public DateTime? VerifiedAt { get; private set; }
    public DateTime? RevokedAt { get; private set; }
    public DateTime CreatedAt { get; private set; }
    public DateTime UpdatedAt { get; private set; }

    private TripPickupChallenge() { }

    public static TripPickupChallenge Create(Guid challengeId, Guid tripId, int matchingRound,
        Guid reservationId, string driverId, string pinProtected, DateTime expiresAtUtc, DateTime nowUtc)
    {
        if (challengeId == Guid.Empty) throw new ArgumentException("Challenge id required.", nameof(challengeId));
        if (tripId == Guid.Empty) throw new ArgumentException("Trip id required.", nameof(tripId));
        if (matchingRound < 0) throw new ArgumentOutOfRangeException(nameof(matchingRound));
        if (reservationId == Guid.Empty) throw new ArgumentException("Reservation id required.", nameof(reservationId));
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);
        ArgumentException.ThrowIfNullOrWhiteSpace(pinProtected);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var expires = DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc);
        if (expires <= now) throw new ArgumentOutOfRangeException(nameof(expiresAtUtc));
        return new()
        {
            ChallengeId = challengeId,
            TripId = tripId,
            MatchingRound = matchingRound,
            ReservationId = reservationId,
            DriverId = driverId,
            PinProtected = pinProtected,
            State = Active,
            ExpiresAt = expires,
            CreatedAt = now,
            UpdatedAt = now,
        };
    }

    public bool IsCurrentAssignment(Guid tripId, int matchingRound, Guid reservationId, string driverId) =>
        TripId == tripId && MatchingRound == matchingRound && ReservationId == reservationId &&
        string.Equals(DriverId, driverId, StringComparison.Ordinal);

    public void MarkVerified(DateTime nowUtc)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        State = Verified;
        VerifiedAt = now;
        FailedAttempts = 0;
        WindowStartedAt = now;
        LockedUntil = null;
        UpdatedAt = now;
    }

    public void RecordFailure(int failedAttempts, DateTime? windowStartedAt, DateTime? lockedUntil, DateTime nowUtc)
    {
        FailedAttempts = failedAttempts;
        WindowStartedAt = windowStartedAt is { } started ? DateTime.SpecifyKind(started, DateTimeKind.Utc) : null;
        LockedUntil = lockedUntil is { } until ? DateTime.SpecifyKind(until, DateTimeKind.Utc) : null;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
    }

    public void Revoke(DateTime nowUtc)
    {
        if (State == Revoked) return;
        State = Revoked;
        RevokedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        UpdatedAt = RevokedAt.Value;
    }

    public void Expire(DateTime nowUtc)
    {
        if (State is Revoked or Expired) return;
        State = Expired;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
    }
}
