namespace Driver.Application;

/// <summary>
/// Minimal typed outcomes for the W7 guarded ReleaseDriver primitive
/// (B-W07-02…B-W07-03). No HTTP, no general result framework. Caller
/// cancellation propagates as <see cref="OperationCanceledException"/>,
/// never as an outcome. Contradictory durable truth and unexpected
/// invariants stay loud (exceptions), never mapped to these outcomes.
///
/// Stable policy for a stale request against a NEWER current owner
/// (docs/01 §6.5 RHI-005, task §21): present-tense ownership wins the
/// classification — the result is <see cref="StaleReservationConflict"/>,
/// never a claim that the old R owns the driver now. Historical
/// idempotence of the old R remains observable through
/// <c>QueryReservationOutcome</c> (<c>HistoricallyReleased</c>), which is
/// the read path for "was my old release durable?".
///
/// Replay identity: current row already released through the guarded path
/// with exact (D,T,R) history → <see cref="ReplayAlreadyReleased"/> with no
/// write and no increment — even when a newer reservation has since become
/// current only if... no: when a newer R2 is current, the stale R1 request
/// is <see cref="StaleReservationConflict"/> (R2 untouched, R1 never
/// resurrected). Replay applies when no other owner holds the driver.
/// </summary>
public abstract record ReleaseDriverOutcome
{
    /// <summary>
    /// First success: RESERVED(R,T) → AVAILABLE with exactly one version
    /// increment, and history R marked released — atomically. Carries the
    /// bounded post-commit projection seam (always deferred in Slice 1,
    /// never authority).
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
