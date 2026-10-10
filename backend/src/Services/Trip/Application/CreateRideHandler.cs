using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// Narrow application operation owning CreateRide orchestration:
// auth-derived RiderId, validated request, fare policy, result
// classification. It creates the domain aggregate via Trip.Create and
// delegates every persistence mechanic (reads, atomic claim+Trip
// transaction, unique-conflict classification) to TripRepository.
//
// Domain owns Trip creation invariants/GeoPoint/FareSnapshot semantics.
// Infrastructure owns SQL/EF/transaction/unique-constraint mechanics.
//
// Transaction timeline (TripRepository.TryCreateWithClaimAsync, default Read
// Committed; unique indexes arbitrate):
//
//   fast path (reads, no transaction):
//     committed claim exists -> replay (same fingerprint) / conflict
//     visible active Trip    -> ActiveTripConflict (sequential optimization)
//   atomic path (one transaction):
//     INSERT claim ON CONFLICT DO NOTHING; loser inspects the winner,
//     winner inserts Trip; active-index loser rolls back with no orphan
//     claim and reports the canonical active Trip.
//
// Crash analysis:
//   before claim INSERT      -> no rows; retry creates fresh.
//   after claim, before Trip -> uncommitted; rollback removes claim.
//   after COMMIT, response lost -> same-key retry hits the fast-path claim
//     lookup and returns the canonical Trip; no second Trip (RHI-006/031).
public sealed class CreateRideHandler(TripRepository repository)
{
    public async Task<CreateRideResult> HandleAsync(
        string riderId,
        string idempotencyKey,
        double pickupLat,
        double pickupLon,
        double dropoffLat,
        double dropoffLon,
        DateTime nowUtc,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(riderId) || riderId.Length > 128)
        {
            return CreateRideResult.Invalid("Rider identity is invalid.");
        }

        if (!IdempotencyKeyValidator.TryValidate(idempotencyKey, out var key, out var keyError))
        {
            return CreateRideResult.Invalid(keyError ?? "Idempotency-Key is invalid.");
        }

        GeoPoint pickup;
        GeoPoint dropoff;
        try
        {
            pickup = new GeoPoint(pickupLat, pickupLon);
            dropoff = new GeoPoint(dropoffLat, dropoffLon);
        }
        catch (Exception ex) when (ex is ArgumentOutOfRangeException or ArgumentException)
        {
            return CreateRideResult.Invalid(ex.Message);
        }

        var fingerprint = CreateRideFingerprint.Compute(
            pickup.Latitude, pickup.Longitude, dropoff.Latitude, dropoff.Longitude);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        // Fast path (no transaction): an already-committed claim decides
        // replay vs conflict without creating anything.
        var existing = await repository.FindClaimAsync(riderId, key, cancellationToken)
            .ConfigureAwait(false);
        if (existing is not null)
        {
            return await ResolveExistingClaimAsync(existing, fingerprint, cancellationToken)
                .ConfigureAwait(false);
        }

        // Sequential fast path: a visible active Trip means a different-key
        // create must conflict without touching the database further. This is
        // an optimization only; the partial unique index is final authority
        // under race (both contenders can observe none here).
        var visibleActive = await repository.FindActiveTripIdAsync(riderId, cancellationToken)
            .ConfigureAwait(false);
        if (visibleActive is not null)
        {
            return CreateRideResult.ActiveConflict(visibleActive.Value);
        }

        // Server-owned frozen fare: computed once for the winning attempt.
        // Replays return the stored FareSnapshot and never recompute.
        var fare = P0FarePolicy.Freeze(pickup, dropoff, now);
        Domain.Trip trip;
        try
        {
            trip = Domain.Trip.Create(Guid.NewGuid(), riderId, pickup, dropoff, fare, now);
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
        {
            return CreateRideResult.Invalid(ex.Message);
        }

        try
        {
            var (claimed, winner) = await repository.TryCreateWithClaimAsync(
                trip, key, fingerprint, now, cancellationToken).ConfigureAwait(false);

            if (!claimed)
            {
                // A concurrent winner claimed the key first (or committed
                // between our fast-path read and the transaction). Nothing
                // was written by this call; resolve against the winner.
                if (winner is null)
                {
                    return CreateRideResult.Failure();
                }

                return await ResolveExistingClaimAsync(winner, fingerprint, cancellationToken)
                    .ConfigureAwait(false);
            }

            return CreateRideResult.Created(trip);
        }
        catch (ActiveRiderConflictException)
        {
            // Different-key same-Rider race lost: the partial unique index is
            // final authority, and our claim already rolled back with the
            // Trip (no orphan loser identity). Report the canonical winner.
            var active = await repository.FindActiveTripIdAsync(riderId, cancellationToken)
                .ConfigureAwait(false);
            return active is null
                ? CreateRideResult.Failure()
                : CreateRideResult.ActiveConflict(active.Value);
        }
        catch (Exception)
        {
            // Defensive: a same-key claim conflict surfacing as an exception
            // (rather than a 0-row ON CONFLICT) re-resolves as replay or
            // conflict instead of a generic failure.
            var recheck = await repository.FindClaimAsync(riderId, key, cancellationToken)
                .ConfigureAwait(false);
            if (recheck is not null)
            {
                return await ResolveExistingClaimAsync(recheck, fingerprint, cancellationToken)
                    .ConfigureAwait(false);
            }

            return CreateRideResult.Failure();
        }
    }

    private async Task<CreateRideResult> ResolveExistingClaimAsync(
        RideCreateKey claim, string fingerprint, CancellationToken ct)
    {
        if (!string.Equals(claim.RequestFingerprint, fingerprint, StringComparison.Ordinal))
        {
            return CreateRideResult.Conflict(claim.TripId);
        }

        var trip = await repository.GetAsync(claim.TripId, ct).ConfigureAwait(false);
        if (trip is null)
        {
            // Atomicity invariant broken: committed claim without Trip.
            // Never invent a Trip; surface infrastructure failure.
            return CreateRideResult.Failure();
        }

        return CreateRideResult.Replay(trip);
    }
}
