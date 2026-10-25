using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public enum CancelTripStatus { Cancelled, NotFound, Conflict, Unknown }
public sealed record CancelTripResult(CancelTripStatus Status, Domain.Trip? Snapshot = null);

public sealed class CancelTripHandler(DbContextOptions<TripDbContext> options)
{
    public async Task<CancelTripResult> HandleAsync(Guid tripId, string riderId,
        long expectedVersion, CancellationToken ct = default)
    {
        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            // Serialize cancellation with late reservation evidence. Other writers
            // still use the aggregate version predicate and cannot resurrect it.
            var rows = await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct);
            var row = rows.SingleOrDefault();
            if (row is null || row.RiderId != riderId) return new(CancelTripStatus.NotFound);
            var trip = TripMapper.ToDomain(row);
            if (trip.State != TripState.Cancelled && trip.Version != expectedVersion)
                return new(CancelTripStatus.Conflict, trip);
            if (trip.State is not (TripState.Matching or TripState.DriverReserved or
                TripState.DriverAccepted or TripState.ReadyToStart or TripState.Recovering or TripState.Cancelled))
                return new(CancelTripStatus.Conflict, trip);

            var now = DateTime.UtcNow;
            var outcome = trip.CancelBeforeStart(now);
            if (outcome.Compensation.DriverReleaseNeeded)
                await TripCleanupStore.AddAsync(db, tripId, "ReleaseReservation",
                    trip.ReservationId!.Value.ToString("D"), trip.AssignedDriverId, trip.MatchingRound, now, ct);
            if (outcome.Compensation.PaymentVoidNeeded && await TripWorkflow.FindAsync(db, tripId, ct) is null)
                await TripCleanupStore.AddAsync(db, tripId, "VoidAuthorization",
                    trip.PaymentOperationKey!, trip.AssignedDriverId, trip.MatchingRound, now, ct);
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            return new(CancelTripStatus.Cancelled, trip);
        }
        catch (Exception ex) when (ex is TripConcurrencyConflictException or TimeoutException or
            System.IO.IOException || ex is NpgsqlException { IsTransient: true } ||
            ex is DbUpdateException { InnerException: NpgsqlException { IsTransient: true } })
        {
            // A lost commit response is UNKNOWN. The client refetches this Trip;
            // it must not create a new ride or assume cleanup has completed.
            return new(CancelTripStatus.Unknown);
        }
    }
}
