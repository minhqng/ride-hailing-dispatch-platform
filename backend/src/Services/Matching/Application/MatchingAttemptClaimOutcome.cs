namespace Matching.Application;

/// <summary>
/// A claimed attempt as returned on success: the original durable identities, never reminted.
/// </summary>
public sealed record ClaimedAttempt(
    Guid TripId,
    int MatchingRound,
    int Ordinal,
    string DriverId,
    Guid ReservationId,
    int ObservedDriverVersion);

/// <summary>
/// Read-only recovery view of one attempt. For IN_FLIGHT/UNKNOWN the reason states that remote
/// reconciliation of the same reservation is required.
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
/// Typed outcomes for the local claim primitive (<c>READY → IN_FLIGHT</c>). Ordinary contention
/// is an outcome, never an exception; cancellation propagates and unexpected invariants stay loud.
/// </summary>
public abstract record MatchingAttemptClaimOutcome
{
    /// <summary>Exactly one worker won the durable claim.</summary>
    public sealed record Claimed(ClaimedAttempt Attempt) : MatchingAttemptClaimOutcome;

    /// <summary>The target ordinal is already owned: a duplicate claim, never a second winner.</summary>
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

    /// <summary>An earlier ordinal is not REJECTED: ordered progression forbids skipping.</summary>
    public sealed record PredecessorNotConclusivelyRejected(
        Guid TripId, int MatchingRound, int Ordinal, int BlockingOrdinal, string BlockingStatus)
        : MatchingAttemptClaimOutcome;

    public sealed record RoundNotFound(Guid TripId, int MatchingRound) : MatchingAttemptClaimOutcome;

    public sealed record AttemptNotFound(Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptClaimOutcome;

    /// <summary>Target is not READY or the round is not PROCESSING. No mutation.</summary>
    public sealed record InvalidTransition(
        Guid TripId, int MatchingRound, int Ordinal, string CurrentStatus)
        : MatchingAttemptClaimOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptClaimOutcome;

    /// <summary>
    /// Matching PostgreSQL is unavailable. A failure around commit leaves the effect unknown
    /// (the attempt may already be IN_FLIGHT); recovery inspects the same attempt. Reason is a
    /// stable <c>degraded:*</c> token, never SQL text.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptClaimOutcome;
}

/// <summary>
/// Typed outcomes for the durable uncertainty primitive (<c>IN_FLIGHT → UNKNOWN</c>). Records
/// uncertainty only; never asserts a Driver effect occurred.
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

    /// <summary>READY (direct READY to UNKNOWN is forbidden) or terminal state. No mutation.</summary>
    public sealed record InvalidTransition(
        Guid TripId, int MatchingRound, int Ordinal, string CurrentStatus)
        : MatchingAttemptUnknownOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptUnknownOutcome;

    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptUnknownOutcome;
}

/// <summary>Typed outcomes for read-only recovery inspection.</summary>
public abstract record MatchingAttemptInspectOutcome
{
    public sealed record Found(MatchingAttemptRecoveryView Attempt) : MatchingAttemptInspectOutcome;

    public sealed record RoundNotFound(Guid TripId, int MatchingRound) : MatchingAttemptInspectOutcome;

    public sealed record AttemptNotFound(Guid TripId, int MatchingRound, int Ordinal) : MatchingAttemptInspectOutcome;

    public sealed record ValidationFailure(string Reason) : MatchingAttemptInspectOutcome;

    public sealed record DependencyUnavailable(string Reason) : MatchingAttemptInspectOutcome;
}
