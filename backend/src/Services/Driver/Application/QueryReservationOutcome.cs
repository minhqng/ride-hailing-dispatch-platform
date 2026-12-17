namespace Driver.Application;

/// <summary>
/// Typed outcomes for the read-only reservation lookup. Absence of a current row and of
/// history is <see cref="NotObserved"/>: no committed matching reservation was visible at
/// this observation point and an in-flight command could still commit later. It is never
/// a definitive never-committed verdict.
/// </summary>
public abstract record QueryReservationOutcome
{
    /// <summary>Permanent exact negative evidence; unlike NotObserved this operation cannot commit later.</summary>
    public sealed record DefinitivelyRejected(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, string Reason) : QueryReservationOutcome;

    /// <summary>
    /// The driver row is currently owned by exactly this (R,T) and durable
    /// history corroborates it. The only success-shaped answer.
    /// </summary>
    public sealed record CurrentlyOwned(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        int Version) : QueryReservationOutcome;

    /// <summary>
    /// Durable history proves R was committed for the original (D,T) and
    /// later released through the guarded Driver path. Historical fact —
    /// says nothing about the current Trip FSM state.
    /// </summary>
    public sealed record HistoricallyCompleted(string DriverId, Guid TripId, Guid ReservationId,
        DateTime CompletedAt, int VersionAtCompletion) : QueryReservationOutcome;

    public sealed record HistoricallyReleased(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        DateTime ReleasedAt) : QueryReservationOutcome;

    /// <summary>
    /// The driver row is currently owned by a different reservation. R is
    /// not current — without claiming R never existed.
    /// </summary>
    public sealed record CurrentlyOwnedByOther(
        string DriverId,
        string Status,
        Guid? CurrentReservationId,
        Guid? CurrentTripId) : QueryReservationOutcome;

    /// <summary>
    /// No committed matching reservation was visible at this observation
    /// point. An in-flight command could still commit later: this is NOT a
    /// terminal negative result.
    /// </summary>
    public sealed record NotObserved(
        string DriverId,
        Guid TripId,
        Guid ReservationId) : QueryReservationOutcome;

    /// <summary>
    /// Current row and history contradict each other (or R names a binding
    /// that contradicts durable history). Explicit invariant-error outcome
    /// — never a fabricated business truth.
    /// </summary>
    public sealed record ContradictoryIdentity(string Reason) : QueryReservationOutcome;

    /// <summary>
    /// Request invalid before any read. No observation made.
    /// </summary>
    public sealed record ValidationFailure(string Reason) : QueryReservationOutcome;

    /// <summary>
    /// The database dependency is unavailable. No observation made — the
    /// answer is unknown, not negative.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : QueryReservationOutcome;
}
