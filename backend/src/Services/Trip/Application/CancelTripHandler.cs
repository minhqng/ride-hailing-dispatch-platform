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
            var repository = new TripRepository(db);
            // Cancellation and late reservation evidence converge through the
            // same Trip Version guard. A losing writer refetches committed truth
            // and either retries cancellation or records exact late cleanup.
            var trip = await repository.GetAsync(tripId, ct);
            if (trip is null || trip.RiderId != riderId) return new(CancelTripStatus.NotFound);
            if (trip.State != TripState.Cancelled && trip.Version != expectedVersion)
            {
                TripTelemetry.RecordTransitionRejected("version_conflict");
                return new(CancelTripStatus.Conflict, trip);
            }
            if (trip.State is not (TripState.Matching or TripState.DriverReserved or
                TripState.DriverAccepted or TripState.DriverArrived or TripState.ReadyToStart or
                TripState.Recovering or TripState.Cancelled))
            {
                TripTelemetry.RecordTransitionRejected("state_conflict");
                return new(CancelTripStatus.Conflict, trip);
            }

            var now = DateTime.UtcNow;
            var wasAlreadyCancelled = trip.State == TripState.Cancelled;
            var outcome = trip.CancelBeforeStart(now);
            PickupChallengeService.RevokeCurrent(db, trip, now);
            await TripWorkflow.RevokeReplacementAdmissionAsync(db, tripId, "trip-cancelled", now, ct);
            if (outcome.Compensation.DriverReleaseNeeded)
                await TripCleanupStore.AddAsync(db, tripId, "ReleaseReservation",
                    trip.ReservationId!.Value.ToString("D"), trip.AssignedDriverId, trip.MatchingRound, now, ct);
            if (outcome.Compensation.PaymentVoidNeeded && await TripWorkflow.FindAsync(db, tripId, ct) is null)
                await TripCleanupStore.AddAsync(db, tripId, "VoidAuthorization",
                    trip.PaymentOperationKey!, trip.AssignedDriverId, trip.MatchingRound, now, ct);
            // Stage the fact for every pre-start cancellation. Matching may own
            // a PROCESSING round even when Trip had a reservation (its local
            // RESERVED commit can be lost); a terminal RESERVED round simply
            // acknowledges the fact as a no-op.
            await TripWorkflow.StageMatchingCancellationRequestAsync(db, trip, now, ct);
            await repository.SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            if (!wasAlreadyCancelled) TripTelemetry.RecordTripCancelled();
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
