using Matching.Infrastructure.Persistence;

namespace Matching.Application;

// Internal conclusions can only be created by mapping the typed authority reply.
// No public finalization API accepts a caller-supplied success flag or state string.
internal sealed record ReservationEvidence(string? TerminalStatus, AttemptExecutionKind Kind, string Reason, int? DriverVersion = null)
{
    internal static ReservationEvidence Query(ClaimedAttempt id, ReservationQueryReply reply) => reply switch
    {
        ReservationQueryReply.DefinitivelyRejected r => Rejected(id, r.DriverId, r.TripId, r.ReservationId, r.ExpectedVersion, r.Reason),
        ReservationQueryReply.CurrentlyOwned r => Owned(id, r.DriverId, r.TripId, r.ReservationId, r.Version),
        ReservationQueryReply.HistoricallyReleased r => Exact(id, r.DriverId, r.TripId, r.ReservationId) && r.ReleasedAt != default
            ? new(MatchingAttemptStatuses.Rejected, AttemptExecutionKind.Rejected, "proven:historically-released")
            : Invariant("historical-binding-mismatch"),
        ReservationQueryReply.HistoricallyCompleted r => Exact(id, r.DriverId, r.TripId, r.ReservationId) && r.CompletedAt != default
            ? Unresolved("proven:historically-completed:not-a-release")
            : Invariant("historical-completion-binding-mismatch"),
        ReservationQueryReply.NotObserved r => Exact(id, r.DriverId, r.TripId, r.ReservationId)
            ? Unresolved("not-observed") : Invariant("query-binding-mismatch"),
        ReservationQueryReply.CurrentlyOwnedByOther r =>
            r.DriverId == id.DriverId && r.CurrentReservationId is not null && r.CurrentReservationId != Guid.Empty &&
            r.CurrentTripId is not null && r.CurrentTripId != Guid.Empty &&
            r.CurrentReservationId != id.ReservationId && r.Status is "RESERVED" or "ON_TRIP"
                ? Unresolved("currently-owned-by-other:historical-fence-required") : Invariant("other-owner-binding-mismatch"),
        ReservationQueryReply.ContradictoryIdentity r => Invariant(r.Reason),
        ReservationQueryReply.ValidationFailure r => new(null, AttemptExecutionKind.ValidationFailure, r.Reason),
        ReservationQueryReply.DependencyUnavailable r => new(null, AttemptExecutionKind.DependencyUnavailable, r.Reason),
        _ => Invariant("unsupported-query-reply")
    };

    internal static ReservationEvidence Reserve(ClaimedAttempt id, ReservationReserveReply reply) => reply switch
    {
        ReservationReserveReply.DefinitivelyRejected r => Rejected(id, r.DriverId, r.TripId, r.ReservationId, r.ExpectedVersion, r.Reason),
        ReservationReserveReply.Reserved r => Owned(id, r.DriverId, r.TripId, r.ReservationId, r.Version),
        ReservationReserveReply.ReplaySuccess r => Owned(id, r.DriverId, r.TripId, r.ReservationId, r.Version),
        ReservationReserveReply.DifferentReservationConflict r => r.Reason switch
        {
            "contradictory-trip-binding" or "reservation-identity-unique" or "active-trip-owned" => Invariant(r.Reason),
            "different-reservation" or "already-consumed" => Unresolved(r.Reason + ":query-required"),
            _ => Invariant("unsupported-reserve-conflict:" + r.Reason)
        },
        ReservationReserveReply.VersionConflict => Unresolved("version-conflict:query-required"),
        ReservationReserveReply.NotAvailable r => Unresolved("not-available:" + r.Reason + ":query-required"),
        ReservationReserveReply.NotFound => Unresolved("not-found:query-required"),
        ReservationReserveReply.ContradictoryIdentity r => Invariant(r.Reason),
        ReservationReserveReply.ValidationFailure r => new(null, AttemptExecutionKind.ValidationFailure, r.Reason),
        ReservationReserveReply.DependencyUnavailable r => new(null, AttemptExecutionKind.DependencyUnavailable, r.Reason),
        _ => Invariant("unsupported-reserve-reply")
    };

    private static ReservationEvidence Owned(ClaimedAttempt id, string driver, Guid trip, Guid reservation, int version) =>
        Exact(id, driver, trip, reservation) && version > id.ObservedDriverVersion
            ? new(MatchingAttemptStatuses.Reserved, AttemptExecutionKind.Reserved, "proven:currently-owned", version)
            : Invariant("success-binding-or-version-mismatch");

    private static ReservationEvidence Rejected(ClaimedAttempt id, string driver, Guid trip, Guid reservation,
        int expectedVersion, string reason) => Exact(id, driver, trip, reservation) &&
        expectedVersion == id.ObservedDriverVersion && !string.IsNullOrWhiteSpace(reason)
            ? new(MatchingAttemptStatuses.Rejected, AttemptExecutionKind.Rejected, "proven:never-committed:" + reason)
            : Invariant("rejection-binding-or-version-mismatch");

    private static bool Exact(ClaimedAttempt id, string driver, Guid trip, Guid reservation) =>
        string.Equals(id.DriverId, driver, StringComparison.Ordinal) && id.TripId == trip && id.ReservationId == reservation;

    internal static ReservationEvidence Invariant(string reason) => new(null, AttemptExecutionKind.InvariantError, reason);
    internal static ReservationEvidence Unresolved(string reason) => new(null, AttemptExecutionKind.Unresolved, reason);
}

public enum AttemptExecutionKind
{
    Reserved, Rejected, Unresolved, NotPermitted, ValidationFailure, InvariantError,
    DependencyUnavailable, StaleObservation, LocalState
}

public sealed record AttemptExecutionOutcome(AttemptExecutionKind Kind, string Reason,
    ClaimedAttempt? Identity = null, string? DurableStatus = null, int? DriverVersion = null);
