namespace Matching.Application;

/// <summary>
/// One stable claimed attempt as returned on success: the original durable
/// identities, never reminted. Driver, reservation, and observed version are
/// echoed from the persisted ledger row that was atomically transitioned.
/// </summary>
public sealed record ClaimedAttempt(
    Guid TripId,
    int MatchingRound,
    int Ordinal,
    string DriverId,
    Guid ReservationId,
    int ObservedDriverVersion);

/// <summary>
/// Bounded local recovery inspection view (U1 foundation only). Returned by a
/// read-only lookup that never mutates, never sends HTTP, never mints a new
/// reservation identity, and never advances the ordinal. For
/// <c>IN_FLIGHT</c>/<c>UNKNOWN</c> the reason truthfully states that remote
/// reconciliation of the SAME reservation is required; for other states it
/// states that no reconciliation is owned by this primitive.
/// </summary>
public sealed record MatchingAttemptRecoveryView(
    Guid TripId,
    int MatchingRound,
    int Ordinal,
    string DriverId,
    Guid ReservationId,
    int ObservedDriverVersion,
    string Status,
    string RecoveryReason);

/// <summary>
/// Typed outcomes for the Driver-independent local claim primitive
/// (<c>READY → IN_FLIGHT</c>). Ordinary contention (duplicate workers,
/// ordering, dual-gate blocks) is an outcome, never an exception. Caller
/// cancellation propagates as <see cref="OperationCanceledException"/>;
/// unexpected invariants and bug-class database errors stay loud.
/// </summary>
public abstract record MatchingAttemptClaimOutcome
{
    /// <summary>Exactly one worker won the durable claim.</summary>
    public sealed record Claimed(ClaimedAttempt Attempt) : MatchingAttemptClaimOutcome;

    /// <summary>
    /// The target ordinal is already owned (IN_FLIGHT/UNKNOWN/RESERVED):
    /// a duplicate same-attempt claim. Follower, never a second winner.
    /// </summary>
    public sealed record AlreadyClaimed(
        Guid TripId, int MatchingRound, int Ordinal, string CurrentStatus)
        : MatchingAttemptClaimOutcome;

    /// <summary>Another attempt in this round is IN_FLIGHT: blocked.</summary>
    public sealed record BlockedByActiveAttempt(
        Guid TripId, int MatchingRound, int Ordinal, int BlockingOrdinal)
        : MatchingAttemptClaimOutcome;

    /// <summary>Another attempt in this round is UNKNOWN: blocked.</summary>
    public sealed record BlockedByUncertainAttempt(
        Guid TripId, int MatchingRound, int Ordinal, int BlockingOrdinal)
        : MatchingAttemptClaimOutcome;

    /// <summary>A RESERVED winner already owns this round: permanently blocked.</summary>
    public sealed record BlockedByConfirmedWinner(
        Guid TripId, int MatchingRound, int Ordinal, int BlockingOrdinal)
        : MatchingAttemptClaimOutcome;

    /// <summary>
    /// An earlier ordinal is not conclusively REJECTED (READY/IN_FLIGHT/
    /// UNKNOWN/RESERVED): ordered progression forbids skipping.
    /// </summary>
    public sealed record PredecessorNotConclusivelyRejected(
        Guid TripId, int MatchingRound, int Ordinal, int BlockingOrdinal, string BlockingStatus)
        : MatchingAttemptClaimOutcome;

    public sealed record RoundNotFound(Guid TripId, int MatchingRound) : MatchingAttemptClaimOutcome;

    public sealed record AttemptNotFound(Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptClaimOutcome;

    /// <summary>
    /// Target is not READY (e.g. REJECTED terminal) or the round is not
    /// locally eligible (non-PROCESSING). No mutation occurred.
    /// </summary>
    public sealed record InvalidTransition(
        Guid TripId, int MatchingRound, int Ordinal, string CurrentStatus)
        : MatchingAttemptClaimOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptClaimOutcome;

    /// <summary>
    /// A dependency is unavailable (Matching PostgreSQL
    /// connection/shutdown/timeout failure). The requested claim could not be
    /// confirmed: a failure around commit observation leaves the durable
    /// effect UNKNOWN — the attempt may already be IN_FLIGHT. Recovery is
    /// always inspection of the SAME logical attempt, never a new identity.
    /// Reason is a stable <c>degraded:*</c> token, never SQL text.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptClaimOutcome;
}

/// <summary>
/// Typed outcomes for the durable uncertainty primitive
/// (<c>IN_FLIGHT → UNKNOWN</c>). Records uncertainty only; never asserts any
/// Driver effect occurred. No timeout detector or HTTP adapter calls this in
/// U1 production.
/// </summary>
public abstract record MatchingAttemptUnknownOutcome
{
    public sealed record MarkedUnknown(ClaimedAttempt Attempt) : MatchingAttemptUnknownOutcome;

    /// <summary>Same reservation already UNKNOWN: idempotent no-op, no write.</summary>
    public sealed record AlreadyUnknown(
        Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptUnknownOutcome;

    /// <summary>Supplied reservation does not own this attempt: no mutation.</summary>
    public sealed record ReservationMismatch(
        Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptUnknownOutcome;

    public sealed record RoundNotFound(Guid TripId, int MatchingRound) : MatchingAttemptUnknownOutcome;

    public sealed record AttemptNotFound(Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptUnknownOutcome;

    /// <summary>
    /// Predecessor is READY (direct READY→UNKNOWN forbidden) or terminal
    /// RESERVED/REJECTED (never downgraded). No mutation occurred.
    /// </summary>
    public sealed record InvalidTransition(
        Guid TripId, int MatchingRound, int Ordinal, string CurrentStatus)
        : MatchingAttemptUnknownOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptUnknownOutcome;

    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptUnknownOutcome;
}

/// <summary>
/// Typed outcomes for bounded local recovery inspection. Read-only; never
/// mutates, never sends HTTP, never mints identities.
/// </summary>
public abstract record MatchingAttemptInspectOutcome
{
    public sealed record Found(MatchingAttemptRecoveryView Attempt) : MatchingAttemptInspectOutcome;

    public sealed record RoundNotFound(Guid TripId, int MatchingRound) : MatchingAttemptInspectOutcome;

    public sealed record AttemptNotFound(Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptInspectOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptInspectOutcome;

    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptInspectOutcome;
}
