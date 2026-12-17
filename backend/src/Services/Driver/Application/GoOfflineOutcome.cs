namespace Driver.Application;

/// <summary>
/// Typed outcomes for the persisted GoOffline command. Caller cancellation propagates as
/// <see cref="OperationCanceledException"/>. An already-OFFLINE driver is a replay-safe
/// success with no second increment (<see cref="AlreadyOffline"/>); a RESERVED/ON_TRIP
/// driver is never detached (<see cref="NotAvailable"/>).
/// </summary>
public abstract record GoOfflineOutcome
{
    /// <summary>
    /// AVAILABLE → OFFLINE at exactly original version + 1. Carries the bounded
    /// post-commit projection seam (always deferred).
    /// </summary>
    public sealed record WentOffline(
        string DriverId,
        int Version,
        ReservationProjectionOutcome Projection) : GoOfflineOutcome;

    /// <summary>
    /// Already OFFLINE: the desired end state holds. No write, no version increment, and
    /// no durable command history is kept.
    /// </summary>
    public sealed record AlreadyOffline(
        string DriverId,
        int Version) : GoOfflineOutcome;

    /// <summary>
    /// Row exists but is RESERVED or ON_TRIP: offline must not detach an
    /// owned assignment. No mutation, no release. Reason names the observed
    /// status token.
    /// </summary>
    public sealed record NotAvailable(string Reason) : GoOfflineOutcome;

    /// <summary>
    /// AVAILABLE row exists but <c>currentVersion != expectedVersion</c>.
    /// Stale evidence never transitions silently. No mutation.
    /// </summary>
    public sealed record VersionConflict(int CurrentVersion) : GoOfflineOutcome;

    /// <summary>A delayed lifecycle command lost the durable session/sequence fence.</summary>
    public sealed record StaleCommand(string Reason) : GoOfflineOutcome;

    /// <summary>No driver row for this id. No mutation.</summary>
    public sealed record NotFound() : GoOfflineOutcome;

    /// <summary>
    /// Request invalid before any side effect. No mutation.
    /// </summary>
    public sealed record ValidationFailure(string Reason) : GoOfflineOutcome;

    /// <summary>
    /// Same explicit dependency allowlist as Reserve/Release. Around the
    /// commit boundary the effect is UNKNOWN: retry the SAME
    /// (driverId, expectedVersion); a committed offline converges to
    /// <see cref="AlreadyOffline"/>.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : GoOfflineOutcome;

    /// <summary>
    /// The connection failed while COMMIT was in flight. The caller must
    /// read the Driver authority before treating the operation as rejected.
    /// </summary>
    public sealed record CommitOutcomeUnknown(string Reason) : GoOfflineOutcome;
}
