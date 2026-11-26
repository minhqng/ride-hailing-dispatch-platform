using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

/// <summary>
/// Narrow Trip-side port over Driver's authority. Trip never writes Driver
/// state directly; the adapter forwards the exact guarded internal calls.
/// </summary>
public interface IDriverOfferAuthority
{
    Task<DriverAssignmentState?> AssignmentAsync(string driverId, CancellationToken ct);

    Task<DriverRuntimeResult> ReleaseAsync(DriverRuntimeCommand command, CancellationToken ct);
}

public sealed class DriverOfferAuthority(DriverAuthorityClient client) : IDriverOfferAuthority
{
    public Task<DriverAssignmentState?> AssignmentAsync(string driverId, CancellationToken ct) =>
        client.AssignmentAsync(driverId, ct);

    public Task<DriverRuntimeResult> ReleaseAsync(DriverRuntimeCommand command, CancellationToken ct) =>
        client.ExecuteAsync("Release", command, ct);
}

public enum DriverOfferExecutionOutcome
{
    Expired,
    Rejected,
    AlreadyResolved,
    StaleOffer,
    ActiveTripNotFound,
    UnknownOutcome
}

public sealed record DriverOfferExecutionResult(
    DriverOfferExecutionOutcome Outcome, long? StatusVersion = null);

public enum DriverOfferRowDecision { Proceed, AlreadyResolved, Stale }

/// <summary>
/// One conclusion path shared by the explicit Reject/Expire endpoint and the
/// abandoned-offer sweeper. The durable ReleaseReservation obligation is
/// written before any remote effect; Driver's guarded release is replayed by
/// reservation identity; Trip's guarded conclusion is idempotent.
/// </summary>
public static class DriverOfferConclusion
{
    public static DriverOfferRowDecision Decide(
        string? state,
        string? assignedDriverId,
        Guid? reservationId,
        int matchingRound,
        string driverId,
        Guid requestedReservationId,
        int requestedRound)
    {
        if (state == "MATCHING" && assignedDriverId is null && reservationId is null &&
            matchingRound >= requestedRound)
            return DriverOfferRowDecision.AlreadyResolved;
        if (state != "DRIVER_RESERVED" ||
            !string.Equals(assignedDriverId, driverId, StringComparison.Ordinal) ||
            reservationId != requestedReservationId || matchingRound != requestedRound)
            return DriverOfferRowDecision.Stale;
        return DriverOfferRowDecision.Proceed;
    }

    public static async Task<DriverOfferExecutionResult> ExecuteAsync(
        TripDbContext db,
        DbContextOptions<TripDbContext> options,
        IDriverOfferAuthority authority,
        Guid tripId,
        string driverId,
        Guid reservationId,
        int matchingRound,
        int expectedVersion,
        bool expired,
        DateTime nowUtc,
        CancellationToken ct)
    {
        // Obligation first, re-verified under the Trip row lock. If the offer
        // already moved, no release obligation or remote effect is invented.
        await using (var obligationTx = await db.Database.BeginTransactionAsync(ct))
        {
            await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").LoadAsync(ct);
            var locked = db.Trips.Local.SingleOrDefault(x => x.TripId == tripId);
            if (locked is null)
            {
                await obligationTx.RollbackAsync(ct);
                return new(DriverOfferExecutionOutcome.ActiveTripNotFound);
            }

            var decision = Decide(locked.State, locked.AssignedDriverId, locked.ReservationId,
                locked.MatchingRound, driverId, reservationId, matchingRound);
            if (decision != DriverOfferRowDecision.Proceed)
            {
                await obligationTx.RollbackAsync(ct);
                return new(decision == DriverOfferRowDecision.AlreadyResolved
                    ? DriverOfferExecutionOutcome.AlreadyResolved
                    : DriverOfferExecutionOutcome.StaleOffer, locked.Version);
            }

            await TripCleanupStore.AddAsync(db, tripId, "ReleaseReservation",
                reservationId.ToString("D"), driverId, matchingRound, nowUtc, ct);
            await db.SaveChangesAsync(ct);
            await obligationTx.CommitAsync(ct);
        }

        var command = new DriverRuntimeCommand(reservationId, tripId, driverId,
            reservationId, matchingRound, expectedVersion,
            DriverOfferPolicy.CorrelationId(reservationId),
            ReleaseReason: expired ? "expired" : "rejected");
        var release = await authority.ReleaseAsync(command, ct);
        if (release.Outcome is "UnknownOutcome" or "DependencyUnavailable")
            return new(DriverOfferExecutionOutcome.UnknownOutcome);
        if (release.Outcome is not ("Applied" or "Replay"))
            return new(DriverOfferExecutionOutcome.StaleOffer);

        return await ConcludeAsync(tripId, driverId, reservationId, matchingRound, expired,
            options, ct);
    }

    private static async Task<DriverOfferExecutionResult> ConcludeAsync(
        Guid tripId, string driverId, Guid reservationId, int matchingRound, bool expired,
        DbContextOptions<TripDbContext> options, CancellationToken ct)
    {
        var now = DateTime.UtcNow;
        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (row is null)
            {
                await tx.RollbackAsync(ct);
                return new(DriverOfferExecutionOutcome.ActiveTripNotFound);
            }

            var decision = Decide(row.State, row.AssignedDriverId, row.ReservationId,
                row.MatchingRound, driverId, reservationId, matchingRound);
            if (decision == DriverOfferRowDecision.AlreadyResolved)
            {
                await tx.RollbackAsync(ct);
                return new(DriverOfferExecutionOutcome.AlreadyResolved, row.Version);
            }
            if (decision == DriverOfferRowDecision.Stale)
            {
                await tx.RollbackAsync(ct);
                return new(DriverOfferExecutionOutcome.StaleOffer);
            }

            var trip = TripMapper.ToDomain(row);
            var cleanup = await db.CleanupIntents.FindAsync(
                [tripId, "ReleaseReservation", reservationId.ToString("D")], ct);
            if (cleanup is null || cleanup.DriverId != driverId || cleanup.MatchingRound != matchingRound)
            {
                await tx.RollbackAsync(ct);
                return new(DriverOfferExecutionOutcome.StaleOffer);
            }
            cleanup.ConfirmedAt ??= now;
            PickupChallengeService.RevokeCurrent(db, trip, now);
            if (trip.RescueCount == 0)
            {
                if (trip.ConcludePreAcceptanceRelease(driverId, reservationId, matchingRound, now))
                    await TripWorkflow.StageOrdinaryRematchRequestAsync(db, trip, reservationId, now, ct);
            }
            else
            {
                trip.CancelAfterReplacementRelease(driverId, reservationId, matchingRound, now);
                await TripWorkflow.StageMatchingCancellationRequestAsync(db, trip, now, ct);
            }
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            return new(expired ? DriverOfferExecutionOutcome.Expired : DriverOfferExecutionOutcome.Rejected,
                trip.Version);
        }
        catch (TripConcurrencyConflictException)
        {
            // Another writer concluded first; the next sweep/reconcile reads
            // the committed outcome through the same idempotent decision.
            return new(DriverOfferExecutionOutcome.StaleOffer);
        }
    }
}

/// <summary>
/// Pure sweeper admission predicate. Only Driver's exact current RESERVED
/// assignment for the exact Trip row, with an authoritative <c>reservedAt</c>
/// at or past the shared deadline, is due. Anything unknown is skipped, never
/// silently evicted or locally expired.
/// </summary>
public static class DriverOfferSweep
{
    public static bool IsDue(
        DriverAssignmentState? assignment,
        Guid tripId,
        string driverId,
        Guid reservationId,
        int matchingRound,
        DriverOfferPolicy policy,
        DateTime nowUtc)
    {
        if (assignment is null ||
            !string.Equals(assignment.Status, "RESERVED", StringComparison.Ordinal) ||
            assignment.TripId != tripId ||
            assignment.ReservationId != reservationId ||
            assignment.MatchingRound != matchingRound ||
            !string.Equals(assignment.DriverId, driverId, StringComparison.Ordinal) ||
            assignment.ReservedAt is not { } reservedAt)
            return false;

        return policy.IsExpired(nowUtc, policy.ExpiresAt(reservedAt));
    }
}
