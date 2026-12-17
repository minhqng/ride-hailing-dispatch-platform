namespace Driver.Application;

/// <summary>
/// Typed outcomes for the ReserveDriver command. Caller cancellation propagates as
/// <see cref="OperationCanceledException"/>; unexpected invariants and bug-class database
/// errors stay loud (exceptions).
///
/// Same <c>(driverId, tripId, reservationId)</c> already current is <see cref="ReplaySuccess"/>
/// with no write. Same reservationId with a contradictory trip binding is
/// <see cref="DifferentReservationConflict"/>, never replay success.
/// </summary>
public abstract record ReserveDriverOutcome
{
    /// <summary>Exact never-committed decision, durably fenced against every later replay.</summary>
    public sealed record DefinitivelyRejected(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, string Reason) : ReserveDriverOutcome;

    /// <summary>
    /// First success: AVAILABLE + expectedVersion matched, now
    /// RESERVED(R,T) at exactly original version + 1. Carries the bounded post-commit
    /// projection seam (never authority).
    /// </summary>
    public sealed record Reserved(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        int Version,
        ReservationProjectionOutcome Projection) : ReserveDriverOutcome;

    /// <summary>
    /// Idempotent replay: the row is already RESERVED by this exact
    /// (R,T). No write, no version increment. Precedes the version check:
    /// a retry carries the original observed version.
    /// </summary>
    public sealed record ReplaySuccess(
        string DriverId,
        Guid TripId,
        Guid ReservationId,
        int Version,
        ReservationProjectionOutcome Projection) : ReserveDriverOutcome;

    /// <summary>
    /// Ownership conflict. Covers: RESERVED by a different reservationId
    /// (never overwritten), and same reservationId bound to a contradictory
    /// trip (never replay success). <c>Reason</c> is a stable
    /// narrow token (<c>different-reservation</c>,
    /// <c>contradictory-trip-binding</c>, <c>reservation-identity-unique</c>,
    /// <c>active-trip-owned</c>), never SQL text.
    /// </summary>
    public sealed record DifferentReservationConflict(string Reason) : ReserveDriverOutcome;

    /// <summary>
    /// AVAILABLE row exists but <c>currentVersion != expectedVersion</c>.
    /// No mutation.
    /// </summary>
    public sealed record VersionConflict(int CurrentVersion) : ReserveDriverOutcome;

    /// <summary>
    /// Row exists but status is not AVAILABLE and not replayable RESERVED
    /// (OFFLINE, ON_TRIP). No mutation. <c>Reason</c> names the observed
    /// status token.
    /// </summary>
    public sealed record NotAvailable(string Reason) : ReserveDriverOutcome;

    /// <summary>No driver row for this id. No mutation.</summary>
    public sealed record NotFound() : ReserveDriverOutcome;

    /// <summary>
    /// Request invalid before any side effect (blank driverId, empty
    /// tripId/reservationId, negative expectedVersion). No mutation.
    /// </summary>
    public sealed record ValidationFailure(string Reason) : ReserveDriverOutcome;

    /// <summary>
    /// The database dependency is unavailable (connection lifecycle,
    /// shutdown/refusal, server-side timeout without caller cancel,
    /// transport failure). Pre-effect failures wrote nothing, but a failure
    /// around commit observation leaves the durable effect UNKNOWN — the
    /// reservation may already be durable. Recovery is always retry of the
    /// SAME <c>(driverId, tripId, reservationId, expectedVersion)</c>, which
    /// converges to <see cref="ReplaySuccess"/> when the write committed.
    /// Reason is a stable <c>degraded:*</c> token, never SQL text.
    /// This outcome never promises zero durable write.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : ReserveDriverOutcome;
}
