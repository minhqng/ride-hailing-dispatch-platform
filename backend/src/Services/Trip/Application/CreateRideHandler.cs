using Microsoft.Extensions.DependencyInjection;
using Trip.Domain;
using Trip.Domain.Membership;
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
//
// Exception-path recheck (RHI-006 Ghost Replay repair): the generic catch
// below NEVER reuses the failed request context. PostgreSQL Read Committed
// lets a transaction read its own uncommitted writes, so rechecking through
// the failed context could mistake uncommitted claim/Trip rows for durable
// truth and return Replay for an operation that never committed. Replay
// therefore requires a committed claim AND its committed canonical Trip
// observed through CommittedRideReader (fresh context, separate
// connection); anything less fails closed as InfrastructureFailure so a
// later same-key retry can converge. A recheck outage also fails closed.
public sealed class CreateRideHandler
{
    private readonly TripRepository _repository;
    private readonly CommittedRideReader _committed;
    private readonly TripPricingService _pricing;
    private readonly TripMatchingAdmissionOptions? _matchingAdmission;
    private readonly MembershipService? _membership;

    [ActivatorUtilitiesConstructor]
    public CreateRideHandler(
        TripRepository repository,
        CommittedRideReader committed,
        TripPricingService pricing,
        TripMatchingAdmissionOptions? matchingAdmission = null,
        MembershipService? membership = null)
    {
        _repository = repository;
        _committed = committed;
        _pricing = pricing;
        _matchingAdmission = matchingAdmission;
        _membership = membership;
    }

    // Test/tooling shape: deterministic straight-line pricing, surge off.
    // Production DI always resolves the TripPricingService constructor above.
    public CreateRideHandler(
        TripRepository repository,
        CommittedRideReader committed,
        TripMatchingAdmissionOptions? matchingAdmission = null)
        : this(repository, committed, TripPricingService.CreateDeterministic(), matchingAdmission)
    {
    }

    public async Task<CreateRideResult> HandleAsync(
        string riderId,
        string idempotencyKey,
        double pickupLat,
        double pickupLon,
        double dropoffLat,
        double dropoffLon,
        DateTime nowUtc,
        string? serviceTier = null,
        string? paymentMethod = null,
        Guid? quoteId = null,
        CancellationToken cancellationToken = default,
        string? promoCode = null,
        IReadOnlyList<GeoPoint>? stops = null)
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
        IReadOnlyList<GeoPoint> validatedStops;
        try
        {
            pickup = new GeoPoint(pickupLat, pickupLon);
            dropoff = new GeoPoint(dropoffLat, dropoffLon);
            validatedStops = TripStops.Validate(stops, pickup, dropoff);
        }
        catch (Exception ex) when (ex is ArgumentOutOfRangeException or ArgumentException)
        {
            return CreateRideResult.Invalid(ex.Message);
        }

        if (!TripServiceTier.TryNormalize(serviceTier, out var normalizedTier))
            return CreateRideResult.Invalid("Service tier must be MOTORBIKE, CAR or LARGE_CAR.");
        if (!TripPaymentMethod.TryNormalize(paymentMethod, out var normalizedPayment))
            return CreateRideResult.Invalid("Payment method must be CASH, CARD or WALLET.");
        if (quoteId == Guid.Empty)
            return CreateRideResult.Invalid("quoteId must not be empty.");

        var fingerprint = CreateRideFingerprint.Compute(
            pickup.Latitude, pickup.Longitude, dropoff.Latitude, dropoff.Longitude,
            normalizedTier, normalizedPayment, quoteId, promoCode, validatedStops);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        // Fast path (no transaction): an already-committed claim decides
        // replay vs conflict without creating anything.
        var existing = await _repository.FindClaimAsync(riderId, key, cancellationToken)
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
        //
        // Same-key precedence (RHI-006 before RHI-031): a concurrent winner
        // may have committed our key between the claim read above and this
        // active read. Re-resolve the key first so the loser of a same-key
        // race replays instead of misreporting ActiveTripConflict. Each read
        // observes a fresh Read Committed snapshot, so a just-committed
        // winner is visible here.
        var visibleActive = await _repository.FindActiveTripIdAsync(riderId, cancellationToken)
            .ConfigureAwait(false);
        if (visibleActive is not null)
        {
            var lateClaim = await _repository.FindClaimAsync(riderId, key, cancellationToken)
                .ConfigureAwait(false);
            if (lateClaim is not null)
            {
                return await ResolveExistingClaimAsync(lateClaim, fingerprint, cancellationToken)
                    .ConfigureAwait(false);
            }

            TripTelemetry.RecordTransitionRejected("active_trip");
            return CreateRideResult.ActiveConflict(visibleActive.Value);
        }

        // Server-owned pricing. With a quoteId the persisted quote snapshot is
        // the price authority after lock validation; without one the server
        // prices the request from scratch. Replays return the stored
        // FareSnapshot and never reach this block.
        FareSnapshot fare;
        if (quoteId is { } requestedQuoteId)
        {
            TripQuote? quote;
            try
            {
                quote = await _repository.FindQuoteAsync(requestedQuoteId, riderId, cancellationToken)
                    .ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                throw;
            }
            catch (Exception)
            {
                return CreateRideResult.Failure();
            }

            // Route identity must still be provable at redemption. In
            // Production a routing outage fails closed; Development/test may
            // use the configured straight-line fallback.
            var route = await _pricing.GetRouteAsync(
                pickup, dropoff, normalizedTier, cancellationToken, validatedStops)
                .ConfigureAwait(false);
            if (route.Metrics is null)
                return CreateRideResult.PricingUnavailable(RouteMetricsResult.RouteUnavailable);

            if (!QuoteLockPolicy.TryValidate(
                    quote, riderId, pickup, dropoff, normalizedTier, normalizedPayment,
                    promoCode, route.Metrics, now, _pricing.PriceVersion,
                    out var quoteCode, out var quoteMessage, validatedStops))
            {
                return CreateRideResult.QuoteRejected(quoteCode, quoteMessage);
            }

            // Freeze the QUOTE price, not a fresh recomputation.
            fare = quote!.ToFareSnapshot() with
            {
                FrozenAt = now,
                DistanceMeters = quote.DistanceMeters,
                DistanceSource = quote.DistanceSource,
                RouteHash = quote.RouteHash,
            };
        }
        else
        {
            var membership = _membership is null
                ? MembershipBenefit.Bronze
                : await _membership.GetBenefitAsync(riderId, now, cancellationToken)
                    .ConfigureAwait(false);
            var pricing = await _pricing.PriceAsync(
                pickup, dropoff, now, normalizedTier, promoCode,
                cancellationToken: cancellationToken, membership: membership,
                stops: validatedStops).ConfigureAwait(false);
            if (pricing.Status == PricingStatus.RouteUnavailable)
                return CreateRideResult.PricingUnavailable(
                    pricing.ErrorCode ?? RouteMetricsResult.RouteUnavailable);
            if (pricing.Status is PricingStatus.PromoRejected or PricingStatus.ValidationFailure)
                return CreateRideResult.PricingRejected(
                    pricing.ErrorCode ?? "VALIDATION_FAILED",
                    pricing.Message ?? "The request could not be priced.");
            if (pricing.Pricing is null || pricing.Route is null)
                return CreateRideResult.Failure();

            fare = FareSnapshot.FromPricing(pricing.Pricing, now) with
            {
                DistanceSource = pricing.Route.Source,
                RouteHash = pricing.Route.RouteHash,
            };
        }

        Domain.Trip trip;
        try
        {
            trip = Domain.Trip.Create(
                Guid.NewGuid(), riderId, pickup, dropoff, fare, now,
                normalizedTier, normalizedPayment, validatedStops);
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
        {
            return CreateRideResult.Invalid(ex.Message);
        }

        try
        {
            var (claimed, winner) = await _repository.TryCreateWithClaimAsync(
                trip, key, fingerprint, now, _matchingAdmission?.Enabled == true, cancellationToken).ConfigureAwait(false);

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

            // Metric only for a durable new logical ride; replays return above.
            TripTelemetry.RecordTripCreated();
            return CreateRideResult.Created(trip);
        }
        catch (ActiveRiderConflictException)
        {
            // Same-key precedence before reporting the active winner: our
            // claim rolled back with the Trip, but the committed winner of
            // this key (if any) owns the canonical result. Resolve RHI-006
            // first through fresh committed state, never the rolled-back
            // request context. A recheck outage fails closed so the key stays
            // retryable instead of reporting a possibly wrong conflict.
            RideCreateKey? committedWinner;
            try
            {
                committedWinner = await _committed.FindClaimAsync(riderId, key, cancellationToken)
                    .ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                throw;
            }
            catch (Exception)
            {
                return CreateRideResult.Failure();
            }

            if (committedWinner is not null)
            {
                if (!string.Equals(committedWinner.RequestFingerprint, fingerprint, StringComparison.Ordinal))
                {
                    return CreateRideResult.Conflict(committedWinner.TripId);
                }

                Domain.Trip? committedTrip;
                try
                {
                    committedTrip = await _committed.GetTripAsync(committedWinner.TripId, cancellationToken)
                        .ConfigureAwait(false);
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception)
                {
                    return CreateRideResult.Failure();
                }

                return committedTrip is null
                    ? CreateRideResult.Failure()
                    : CreateRideResult.Replay(committedTrip);
            }

            // Different-key same-Rider race lost: the partial unique index is
            // final authority, and our claim already rolled back with the
            // Trip (no orphan loser identity). Report the canonical winner.
            var active = await _repository.FindActiveTripIdAsync(riderId, cancellationToken)
                .ConfigureAwait(false);
            if (active is null) return CreateRideResult.Failure();
            TripTelemetry.RecordTransitionRejected("active_trip");
            return CreateRideResult.ActiveConflict(active.Value);
        }
        catch (OperationCanceledException)
        {
            // Cancellation is not a business outcome: propagate so the caller
            // observes cancellation, never a fabricated Created/Replay.
            throw;
        }
        catch (Exception)
        {
            // Committed-only reconciliation: resolve exclusively from
            // independently visible committed state (see class header).
            return await ReconcileCommittedAsync(riderId, key, fingerprint, cancellationToken)
                .ConfigureAwait(false);
        }
    }

    // Committed-only exception reconciliation (RHI-006 Ghost Replay repair).
    // Returns Replay solely for a durably committed claim with matching
    // fingerprint AND its durably committed Trip, both read on fresh contexts
    // outside the failed transaction. Returns Conflict for a committed
    // same-key mismatch. Every other case — absent claim, committed claim
    // without its Trip, recheck outage — fails closed as
    // InfrastructureFailure so the original logical key stays retryable and
    // no second Trip is ever fabricated here.
    private async Task<CreateRideResult> ReconcileCommittedAsync(
        string riderId, string key, string fingerprint, CancellationToken cancellationToken)
    {
        RideCreateKey? recheck;
        try
        {
            recheck = await _committed.FindClaimAsync(riderId, key, cancellationToken)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception)
        {
            return CreateRideResult.Failure();
        }

        if (recheck is null)
        {
            return CreateRideResult.Failure();
        }

        if (!string.Equals(recheck.RequestFingerprint, fingerprint, StringComparison.Ordinal))
        {
            return CreateRideResult.Conflict(recheck.TripId);
        }

        Domain.Trip? trip;
        try
        {
            trip = await _committed.GetTripAsync(recheck.TripId, cancellationToken)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception)
        {
            return CreateRideResult.Failure();
        }

        // Committed claim without its Trip: atomicity broken durably. Never
        // invent a Trip; surface infrastructure failure.
        return trip is null ? CreateRideResult.Failure() : CreateRideResult.Replay(trip);
    }

    private async Task<CreateRideResult> ResolveExistingClaimAsync(
        RideCreateKey claim, string fingerprint, CancellationToken ct)
    {
        if (!string.Equals(claim.RequestFingerprint, fingerprint, StringComparison.Ordinal))
        {
            return CreateRideResult.Conflict(claim.TripId);
        }

        var trip = await _repository.GetAsync(claim.TripId, ct).ConfigureAwait(false);
        if (trip is null)
        {
            // Atomicity invariant broken: committed claim without Trip.
            // Never invent a Trip; surface infrastructure failure.
            return CreateRideResult.Failure();
        }

        return CreateRideResult.Replay(trip);
    }
}
