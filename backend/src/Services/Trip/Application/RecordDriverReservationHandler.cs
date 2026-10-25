using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// Internal Trip operation for a CONFIRMED Driver reservation. The caller must
// obtain Reserved/ReplaySuccess from Driver authority, retaining the persisted
// attempt's identities. UNKNOWN Driver outcomes must never call this operation.
// ExpectedTripVersion is the Trip revision observed by that attempt, not the
// Driver OCC version. Transport/authentication belongs to the future ingress.
public sealed record RecordDriverReservationCommand(
    Guid TripId, string DriverId, Guid ReservationId, int MatchingRound, long ExpectedTripVersion);

public enum RecordDriverReservationStatus
{
    Applied, Replay, NotFound, Invalid, Rejected, VersionConflict, Unknown, CleanupRequired
}

public sealed record RecordDriverReservationResult(
    RecordDriverReservationStatus Status, Domain.Trip? Snapshot = null);

public sealed class RecordDriverReservationHandler(DbContextOptions<TripDbContext> options)
{
    public async Task<RecordDriverReservationResult> HandleAsync(
        RecordDriverReservationCommand command, DateTime nowUtc,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(command);
        cancellationToken.ThrowIfCancellationRequested();
        if (command.TripId == Guid.Empty || string.IsNullOrWhiteSpace(command.DriverId) ||
            command.DriverId.Length > 128 || command.ReservationId == Guid.Empty ||
            command.MatchingRound < 0 || command.ExpectedTripVersion < 1)
            return new(RecordDriverReservationStatus.Invalid);

        // Each invocation owns its context: a failed/ambiguous write cannot
        // leak tracked mutations into a retry, including within the same scope.
        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(cancellationToken);
            // Serialize reservation evidence with cancellation before either
            // operation creates cleanup/outbox rows. Both paths lock the Trip
            // first, avoiding a row/outbox lock cycle while retaining exact
            // cleanup for a reservation that loses to cancellation.
            var rows = await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {command.TripId} FOR UPDATE")
                .ToListAsync(cancellationToken);
            var row = rows.SingleOrDefault();
            var repository = new TripRepository(db);
            var trip = row is null ? null : TripMapper.ToDomain(row);
            if (trip?.State is TripState.Cancelled or TripState.MatchFailed)
            {
                await TripCleanupStore.AddAsync(db, command.TripId, "ReleaseReservation",
                    command.ReservationId.ToString("D"), command.DriverId, command.MatchingRound,
                    DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc), cancellationToken);
                await db.SaveChangesAsync(cancellationToken);
                await tx.CommitAsync(cancellationToken);
                return new(RecordDriverReservationStatus.CleanupRequired, trip);
            }
            var decision = Decide(trip, command);
            if (decision is not null)
            {
                await tx.CommitAsync(cancellationToken);
                return decision;
            }

            trip!.RecordDriverReservation(command.DriverId, command.ReservationId,
                command.MatchingRound, nowUtc);
            await repository.SaveAsync(trip, cancellationToken);
            await tx.CommitAsync(cancellationToken);
            return new(RecordDriverReservationStatus.Applied, trip);
        }
        catch (TripConcurrencyConflictException)
        {
            // Reload committed truth. Same-identity contenders converge to
            // replay; different assignments/cancellation are never overwritten.
            return await ReconcileAsync(command, conflict: true, cancellationToken);
        }
        catch (Exception ex) when (IsDependencyFailure(ex))
        {
            // A lost commit response is not proof of rollback. Only a fresh
            // committed exact assignment can establish replay success.
            return await ReconcileAsync(command, conflict: false, cancellationToken);
        }
    }

    private async Task<RecordDriverReservationResult> ReconcileAsync(
        RecordDriverReservationCommand command, bool conflict, CancellationToken cancellationToken)
    {
        try
        {
            var trip = await new CommittedRideReader(options).GetTripAsync(command.TripId, cancellationToken);
            if (trip?.State is TripState.Cancelled or TripState.MatchFailed)
                return await RecordCleanupAsync(command, trip, DateTime.UtcNow, cancellationToken);
            var decision = Decide(trip, command);
            if (decision?.Status == RecordDriverReservationStatus.Replay) return decision;
            if (conflict)
                return decision ?? new(RecordDriverReservationStatus.VersionConflict, trip);
            return new(RecordDriverReservationStatus.Unknown);
        }
        catch (Exception ex) when (IsDependencyFailure(ex))
        {
            return new(RecordDriverReservationStatus.Unknown);
        }
    }

    private async Task<RecordDriverReservationResult> RecordCleanupAsync(
        RecordDriverReservationCommand command, Domain.Trip trip, DateTime now, CancellationToken ct)
    {
        await using var db = new TripDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        await db.Trips.FromSqlInterpolated(
            $"SELECT * FROM trips WHERE trip_id = {command.TripId} FOR UPDATE").ToListAsync(ct);
        await TripCleanupStore.AddAsync(db, command.TripId, "ReleaseReservation",
            command.ReservationId.ToString("D"), command.DriverId, command.MatchingRound,
            DateTime.SpecifyKind(now, DateTimeKind.Utc), ct);
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return new(RecordDriverReservationStatus.CleanupRequired, trip);
    }

    private static RecordDriverReservationResult? Decide(
        Domain.Trip? trip, RecordDriverReservationCommand command)
    {
        if (trip is null) return new(RecordDriverReservationStatus.NotFound);
        if (trip.MatchingRound != command.MatchingRound || TripStateRules.IsTerminal(trip.State))
            return new(RecordDriverReservationStatus.Rejected, trip);
        // Replay precedes expected-version validation: retry retains the original
        // revision. Later lifecycle states are not silently treated as RESERVED.
        if (trip.State == TripState.DriverReserved && trip.AssignedDriverId == command.DriverId &&
            trip.ReservationId == command.ReservationId)
            return new(RecordDriverReservationStatus.Replay, trip);
        if (trip.State != TripState.Matching || trip.AssignedDriverId is not null || trip.ReservationId is not null)
            return new(RecordDriverReservationStatus.Rejected, trip);
        if (trip.Version != command.ExpectedTripVersion)
            return new(RecordDriverReservationStatus.VersionConflict, trip);
        return null;
    }

    // Keep integrity/programming failures loud; cancellation propagates and is
    // never reported as definite failure. Caller retries the same identity.
    private static bool IsDependencyFailure(Exception ex) =>
        ex is TimeoutException or System.IO.IOException ||
        ex is NpgsqlException { IsTransient: true } ||
        ex is DbUpdateException { InnerException: NpgsqlException { IsTransient: true } };
}
