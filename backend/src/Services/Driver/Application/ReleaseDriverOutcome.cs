namespace Driver.Application;

/// <summary>
/// Typed outcomes for the guarded ReleaseDriver command. Caller cancellation propagates as
/// <see cref="OperationCanceledException"/>; contradictory durable truth and unexpected
/// invariants stay loud (exceptions).
///
/// A stale request against a newer current owner is <see cref="StaleReservationConflict"/>:
/// present-tense ownership wins, and the old reservation's history stays observable through
/// <c>QueryReservationOutcome</c> (<c>HistoricallyReleased</c>). <see cref="ReplayAlreadyReleased"/>
/// applies only when no other owner holds the driver.
/// </summary>
public abstract record ReleaseDriverOutcome
{
    /// <summary>
    /// First success: RESERVED(R,T) → AVAILABLE with exactly one version increment, and
    /// history R marked released, atomically. Carries the bounded post-commit projection
    /// seam (never authority).
    /// </summary>
    public sealed record Released(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        int Version,
        ReservationProjectionOutcome Projection) : ReleaseDriverOutcome;

    /// <summary>
    /// Idempotent replay: history proves this exact (D,T,R) was already
    /// released through the guarded path. No write, no version increment,
    /// no history update. Survives process restart (durable identity).
    /// </summary>
    public sealed record ReplayAlreadyReleased(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        int Version,
        ReservationProjectionOutcome Projection) : ReleaseDriverOutcome;

    /// <summary>
    /// The request does not own the driver now. Covers: current RESERVED by
    /// a different reservation (<c>stale-reservation</c>), same current R
    /// with a contradictory trip (<c>trip-mismatch</c>), and a request whose
    /// binding contradicts durable history
    /// (<c>contradictory-identity</c>). No mutation, no ownership claim.
    /// </summary>
    public sealed record StaleReservationConflict(string Reason) : ReleaseDriverOutcome;

    /// <summary>
    /// No driver row for this id. No mutation.
    /// </summary>
    public sealed record NotFound() : ReleaseDriverOutcome;

    /// <summary>
    /// The driver exists but release is not applicable: not currently
    /// reserved and no durable history for R (<c>not-reserved</c>), or the
    /// driver is ON_TRIP where release is the wrong lifecycle operation
    /// (<c>on-trip</c>). No mutation.
    /// </summary>
    public sealed record NotApplicable(string Reason) : ReleaseDriverOutcome;

    /// <summary>
    /// Request invalid before any side effect (blank driverId, empty
    /// tripId/reservationId, unbounded releaseReason). No mutation.
    /// </summary>
    public sealed record ValidationFailure(string Reason) : ReleaseDriverOutcome;

    /// <summary>
    /// The database dependency is unavailable (same explicit allowlist as
    /// Reserve). A failure around commit observation leaves the durable
    /// effect UNKNOWN — recovery retries the SAME (D,T,R) which converges
    /// to <see cref="Released"/> or <see cref="ReplayAlreadyReleased"/>.
    /// This outcome never promises zero durable write.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : ReleaseDriverOutcome;
}
