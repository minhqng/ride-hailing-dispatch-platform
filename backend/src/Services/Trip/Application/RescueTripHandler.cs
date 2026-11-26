using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Messaging;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// W11 Ride Rescue command. The authenticated Driver reports that they cannot
// pick up the current Rider. The Trip stays the SAME Trip and keeps its frozen
// FareSnapshot; only the current assignment becomes superseded.
//
// This operation never opens the replacement matching round. It commits:
//   - Trip RECOVERING with rescueCount + pickup-context revocation;
//   - a durable exact ReleaseReservation obligation for
//     (driverId, reservationId, matchingRound);
//   - the old round's Saga rescue state while retaining the Trip's single
//     Payment authorization effect across replacement assignments.
// The newer round opens only from conclusive DriverReleased evidence.
//
// command identity: (tripId, authenticated driverId, reservationId,
// matchingRound, optional expected trip version). The canonical current
// assignment is always read from the locked Trip row and must match every
// supplied identity (docs/01 §1.4: a bare driverId is not sufficient).
public enum RescueTripStatus
{
    Applied, Replay, NotFound, Invalid, Rejected, LimitReached, VersionConflict, Unknown
}

public sealed record RescueTripResult(RescueTripStatus Status, Domain.Trip? Snapshot = null);

public sealed class RescueTripHandler(DbContextOptions<TripDbContext> options)
{
    public async Task<RescueTripResult> HandleAsync(
        Guid tripId,
        string driverId,
        long? expectedTripVersion,
        Guid? expectedReservationId,
        int? expectedMatchingRound,
        DateTime nowUtc,
        CancellationToken cancellationToken = default,
        FaultPointProvider? faults = null)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (tripId == Guid.Empty || string.IsNullOrWhiteSpace(driverId) ||
            driverId.Length > 128 || expectedTripVersion is < 1 ||
            expectedReservationId is null || expectedReservationId == Guid.Empty ||
            expectedMatchingRound is null or < 0)
            return new(RescueTripStatus.Invalid);

        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(cancellationToken);
            // Serialize rescue with late Driver/Payment evidence for the same
            // Trip. The row lock is the same fence used by cancellation and
            // inbound message handling.
            var rows = await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(cancellationToken);
            var row = rows.SingleOrDefault();
            if (row is null) return new(RescueTripStatus.NotFound);
            var trip = TripMapper.ToDomain(row);

            // An expected assignment assertion is a stale-command fence. Never
            // let an old Driver/round/reservation rescue a newer context.
            if ((expectedReservationId is { } reservationId && trip.ReservationId != reservationId) ||
                (expectedMatchingRound is { } matchingRound && trip.MatchingRound != matchingRound))
                return new(RescueTripStatus.VersionConflict, trip);

            if (trip.State == TripState.Recovering)
            {
                // Lost-response replay: only the exact retained superseded
                // assignment may repair its missing durable intent without
                // mutating the Trip or incrementing rescueCount again.
                if (string.Equals(trip.AssignedDriverId, driverId, StringComparison.Ordinal) &&
                    trip.ReservationId is not null &&
                    (expectedReservationId is null || expectedReservationId == trip.ReservationId) &&
                    (expectedMatchingRound is null || expectedMatchingRound == trip.MatchingRound))
                {
                    PickupChallengeService.RevokeCurrent(db, trip, DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc));
                    await new TripRepository(db).SaveAsync(trip, cancellationToken);
                    await tx.CommitAsync(cancellationToken);
                    await HitPostCommitAsync(faults, cancellationToken);
                    return new(RescueTripStatus.Replay, trip);
                }

                return new(RescueTripStatus.Rejected, trip);
            }

            if (!string.Equals(trip.AssignedDriverId, driverId, StringComparison.Ordinal))
                return new(RescueTripStatus.Rejected, trip);

            if (trip.State is not (TripState.DriverAccepted or TripState.DriverArrived or TripState.ReadyToStart))
                return new(RescueTripStatus.Rejected, trip);

            if (expectedTripVersion is { } expected && trip.Version != expected)
                return new(RescueTripStatus.VersionConflict, trip);

            if (trip.RescueCount >= Domain.Trip.RescueLimit)
                return new(RescueTripStatus.LimitReached, trip);

            if (trip.ReservationId is not { } currentReservation)
                return new(RescueTripStatus.Rejected, trip);

            trip.StartRescue(driverId, currentReservation, trip.MatchingRound,
                DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc));
            PickupChallengeService.RevokeCurrent(db, trip, DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc));
            await new TripRepository(db).SaveAsync(trip, cancellationToken);
            await tx.CommitAsync(cancellationToken);
            TripTelemetry.RecordRescueStarted();
            await HitPostCommitAsync(faults, cancellationToken);
            return new(RescueTripStatus.Applied, trip);
        }
        catch (TripRescueLimitReachedException)
        {
            return new(RescueTripStatus.LimitReached);
        }
        catch (TripConcurrencyConflictException)
        {
            return await ReconcileAsync(tripId, driverId, expectedReservationId,
                expectedMatchingRound, cancellationToken);
        }
        catch (InvalidOperationException)
        {
            // A row-locked domain rejection is an expected stale/illegal
            // command, never a server fault and never a partial mutation.
            return new(RescueTripStatus.Rejected);
        }
        catch (Exception ex) when (IsDependencyFailure(ex))
        {
            // A lost commit response is not proof of rollback. Only committed
            // exact recovery evidence may be reported as replay.
            return await ReconcileAsync(tripId, driverId, expectedReservationId,
                expectedMatchingRound, cancellationToken);
        }
    }

    private async Task<RescueTripResult> ReconcileAsync(
        Guid tripId, string driverId, Guid? expectedReservationId,
        int? expectedMatchingRound, CancellationToken cancellationToken)
    {
        try
        {
            var trip = await new CommittedRideReader(options).GetTripAsync(tripId, cancellationToken);
            if (trip is null) return new(RescueTripStatus.NotFound);
            if (trip.State == TripState.Recovering &&
                string.Equals(trip.AssignedDriverId, driverId, StringComparison.Ordinal) &&
                (expectedReservationId is null || trip.ReservationId == expectedReservationId) &&
                (expectedMatchingRound is null || trip.MatchingRound == expectedMatchingRound))
                return new(RescueTripStatus.Replay, trip);
            return new(RescueTripStatus.Unknown);
        }
        catch (Exception ex) when (IsDependencyFailure(ex))
        {
            return new(RescueTripStatus.Unknown);
        }
    }

    private static async Task HitPostCommitAsync(FaultPointProvider? faults, CancellationToken ct)
    {
        if (faults is null) return;
        // The durable Trip/Saga/intents are already committed. A failure here
        // must surface as UNKNOWN to the caller and be reconciled by refetch,
        // never as a rollback or a second rescue cycle.
        await faults.HitAsync(FaultPointProvider.SagaAfterPersistBeforeDispatch, ct);
        await faults.HitAsync(FaultPointProvider.TripAfterBusinessCommitBeforeResponse, ct);
    }

    // Keep integrity/programming failures loud; cancellation propagates and is
    // never reported as definite failure. Caller retries the same identity.
    private static bool IsDependencyFailure(Exception ex) =>
        ex is TimeoutException or System.IO.IOException ||
        ex is NpgsqlException { IsTransient: true } ||
        ex is DbUpdateException { InnerException: NpgsqlException { IsTransient: true } };
}
