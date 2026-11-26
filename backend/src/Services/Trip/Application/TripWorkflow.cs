using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;

namespace Trip.Application;

public static class TripWorkflow
{
    private const string CompensationPending = "COMPENSATING";
    private const string CancelledStep = "CANCELLED";
    private const string RescuePending = "RECOVERING";
    private const string RescuedStep = "RESCUED";

    // Payment operation identity is per logical Trip effect, never per Driver
    // assignment or Matching round (docs/01 §1.3, §6.9; docs/05C §2.4).
    // Keep the three-argument overload for callers that also carry assignment
    // lineage; matchingRound is intentionally not part of Payment identity.
    public static string OperationKey(Guid tripId, string kind) => $"trip:{tripId:N}:{kind}:v1";
    public static string OperationKey(Guid tripId, string kind, int matchingRound) => OperationKey(tripId, kind);

    public static string VoidOperationKey(string authorizationKey) => $"{authorizationKey}.void";

    // Ordinary matching admission: the same durable transaction that creates
    // the MATCHING Trip stages its deterministic RideRequested command. The
    // relay may publish it later; Matching owns durable receipt and round
    // identity, so replay after a crash converges on the same logical input.
    public static void StageInitialMatchingRequest(TripDbContext db, Domain.Trip trip, DateTime now)
    {
        const string identity = "matching-request-r0";
        if (db.Outbox.Local.Any(x => x.MessageId == TripOutboxMessage.Identity(trip.TripId, identity))) return;
        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, "RideRequested", identity,
            "ride.requested", new
            {
                TripId = trip.TripId,
                MatchingRound = trip.MatchingRound,
                PickupLatitude = trip.Pickup.Latitude,
                PickupLongitude = trip.Pickup.Longitude,
            }, now, trip.TripId.ToString("D"), $"create-ride:{trip.TripId:N}"));
    }

    /// <summary>
    /// Durable Trip-authored cancellation evidence for a round that may still
    /// be PROCESSING. It is written in the same Trip transaction as the
    /// CANCELLED state; Matching decides terminalization from its own ledger.
    /// </summary>
    public static async Task StageMatchingCancellationRequestAsync(TripDbContext db, Domain.Trip trip,
        DateTime now, CancellationToken ct)
    {
        var identity = $"matching-cancel-r{trip.MatchingRound}";
        var messageId = TripOutboxMessage.Identity(trip.TripId, identity);
        if (db.Outbox.Local.Any(x => x.MessageId == messageId) ||
            await db.Outbox.AsNoTracking().AnyAsync(x => x.MessageId == messageId, ct)) return;
        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, "MatchingCancellationRequested",
            identity, "ride.matching-cancelled", new
            {
                TripId = trip.TripId,
                MatchingRound = trip.MatchingRound,
                Reason = "rider-cancelled"
            }, now, trip.TripId.ToString("D"), $"cancel:{trip.TripId:N}"));
    }

    /// <summary>
    /// Canonical ordinary re-entry after a conclusive pre-acceptance release.
    /// The released winner binds the new round to the immediately preceding
    /// Matching round; no replacement admission is manufactured.
    /// </summary>
    public static async Task StageOrdinaryRematchRequestAsync(TripDbContext db, Domain.Trip trip,
        Guid releasedReservationId, DateTime now, CancellationToken ct)
    {
        var identity = $"matching-request-r{trip.MatchingRound}";
        var messageId = TripOutboxMessage.Identity(trip.TripId, identity);
        if (db.Outbox.Local.Any(x => x.MessageId == messageId) ||
            await db.Outbox.AsNoTracking().AnyAsync(x => x.MessageId == messageId, ct)) return;
        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, "RideRequested", identity,
            "ride.requested", new
            {
                TripId = trip.TripId,
                MatchingRound = trip.MatchingRound,
                PickupLatitude = trip.Pickup.Latitude,
                PickupLongitude = trip.Pickup.Longitude,
                SourceReservationId = releasedReservationId
            }, now, trip.TripId.ToString("D"), $"pre-acceptance-release:{releasedReservationId:N}"));
    }

    // Called before the authoritative repository SaveChanges. The Trip's OCC
    // guard and Saga StepVersion protect the entire atomic write, including intents.
    public static async Task StageAsync(TripDbContext db, Domain.Trip trip, CancellationToken ct)
    {
        var now = DateTime.UtcNow;
        var saga = await FindAsync(db, trip.TripId, trip.MatchingRound, ct);
        if (saga is null && trip.State == TripState.Cancelled)
            saga = await FindAsync(db, trip.TripId, ct);
        if (saga is null && trip.State is (TripState.DriverAccepted or TripState.DriverArrived) &&
            await HasSupersededAuthorizationLineageAsync(db, trip.TripId, trip.MatchingRound, ct))
        {
            // A late result for the superseded assignment may be settling its
            // exact cleanup while an out-of-order newer assignment is visible.
            // Do not manufacture a second Saga or enqueue the same Trip-level
            // authorize effect under another assignment's lineage.
            return;
        }
        if (saga is null) saga = AdoptOrCreate(db, trip, now);
        if (saga is null) return;

        // W11 Ride Rescue: the superseded round is compensated by its OWN Saga.
        // The Trip stays RECOVERING with the old matchingRound until the exact
        // release (and, when an authorization succeeded, its exact void) is
        // conclusive. A replacement round gets a separate Saga and fresh
        // operation identities when its Driver accepts.
        if (trip.State == TripState.Recovering)
        {
            saga.RescueRequested = true;
            saga.CancelRequested = false;
            await RequireReleaseAsync(db, trip, saga, now, ct);

            if (saga.CurrentStep != CancelledStep && saga.Status != "COMPENSATED")
            {
                if (!saga.AuthorizationResolved)
                    // Preserve a durable review once the bounded wait expired:
                    // a repair read must not hide the UNKNOWN outcome again.
                    saga.Move(RescuePending,
                        saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" : "PENDING",
                        saga.AuthorizationKey, now, saga.FailureCode ?? "RIDE_RESCUE");
                else if (!saga.AuthorizationSucceeded)
                    saga.Move(RescuePending, "PENDING", null, now,
                        "AUTHORIZATION_FAILED_DURING_RESCUE");
                else
                    // Authorization belongs to the Trip/Fare and is retained
                    // across replacement Drivers; only old reservation cleanup
                    // remains pending. A bounded wait that became review stays
                    // visible until exact release evidence arrives.
                    saga.Move(RescuePending,
                        saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" : "PENDING",
                        null, now, saga.FailureCode ?? "RIDE_RESCUE");
            }

            await TryCompleteRescueAsync(db, trip, saga, now, ct);
            return;
        }

        // A successful Trip-level authorization survives Ride Rescue. When the
        // replacement Driver accepts, bind the same trusted result to that exact
        // assignment and advance without issuing another Payment command.
        if (trip.State is (TripState.DriverAccepted or TripState.DriverArrived) && trip.IsPaymentAuthorized &&
            saga.AuthorizationResolved && saga.AuthorizationSucceeded &&
            string.Equals(trip.PaymentOperationKey, saga.AuthorizationKey, StringComparison.Ordinal))
        {
            trip.MarkPaymentAuthorized(trip.AssignedDriverId!, trip.ReservationId!.Value,
                trip.MatchingRound, saga.AuthorizationKey, now);
            saga.Move("READY_TO_START", "SUCCEEDED", null, now);
        }

        var rescuedAuthorizationNeedsVoid = trip.State == TripState.Cancelled && trip.IsPaymentAuthorized &&
            saga.CurrentStep == RescuedStep && saga.AuthorizationResolved && saga.AuthorizationSucceeded;
        if (trip.State == TripState.Cancelled &&
            ((saga.CurrentStep is not (CancelledStep or RescuedStep) && saga.Status != "COMPENSATED") ||
             rescuedAuthorizationNeedsVoid))
        {
            if (!saga.CancelRequested)
            {
                // Pending stays null unless the authorization outcome is still
                // unknown: a resolved authorization is compensated by void, not
                // by re-sending the authorize command.
                saga.Move(CompensationPending, CompensationPending,
                    saga.AuthorizationResolved ? null : saga.AuthorizationKey, now,
                    trip.CancellationReason ?? TripCancellationReason.RiderCancelled);
                saga.CancelRequested = true;
            }
        }
        if (saga.CancelRequested && trip.State is (TripState.Cancelled or TripState.DriverAccepted or TripState.DriverArrived) &&
            saga.CurrentStep != CancelledStep)
        {
            await RequireReleaseAsync(db, trip, saga, now, ct);
            await FinishCompensationAsync(db, trip, saga, now, ct);
        }

        if (trip.State == TripState.Completed && saga.CaptureKey is null)
        {
            // Physical completion is truth. Capture may only be issued against
            // resolved, succeeded authorization lineage; otherwise record
            // observable review with the SAME pending operation key and wait for
            // the authoritative reply to settle forward (no guessing, no void).
            if (!saga.AuthorizationResolved)
            {
                // Do not overwrite a more specific review reason (e.g. Payment
                // itself already said REQUIRES_REVIEW) once it is visible.
                if (saga.CurrentStep != "PAYMENT_CAPTURE_PENDING" || saga.Status != "REQUIRES_REVIEW")
                    saga.Move("PAYMENT_CAPTURE_PENDING", "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                        "AUTHORIZATION_OUTCOME_UNKNOWN");
                return;
            }
            if (!saga.AuthorizationSucceeded)
            {
                saga.Move("PAYMENT_CAPTURE_PENDING", "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                    "AUTHORIZATION_FAILED_BUT_TRIP_COMPLETED");
                return;
            }
            // Trip payment lineage is authoritative when present; the Saga key is
            // the durable lineage when completion happened before the payment
            // result was recorded on the physical Trip.
            if (!string.IsNullOrWhiteSpace(trip.PaymentOperationKey) &&
                !string.Equals(saga.AuthorizationKey, trip.PaymentOperationKey, StringComparison.Ordinal))
            {
                saga.Move("PAYMENT_CAPTURE_PENDING", "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                    "AUTHORIZATION_LINEAGE_MISMATCH");
                return;
            }
            IssueCapture(db, trip, saga, now);
        }
    }

    // One stable capture identity per Trip round: already-issued captures are
    // never re-created, and the command/Intent share the caller's transaction.
    private static void IssueCapture(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now)
    {
        if (saga.CaptureKey is not null) return;
        saga.CaptureKey = OperationKey(trip.TripId, "capture", saga.MatchingRound);
        saga.Move("PAYMENT_CAPTURE_PENDING", "PENDING", saga.CaptureKey, now);
        EnqueuePayment(db, trip, "CapturePayment", saga.CaptureKey, saga.AuthorizationKey, now);
    }

    // A Saga is created in the same SaveChanges that first observes a durable
    // workflow step. Trips that reached READY_TO_START/IN_PROGRESS/COMPLETED
    // before Saga persistence existed are adopted with their trusted Payment
    // lineage and no fabricated command.
    private static TripSaga? AdoptOrCreate(TripDbContext db, Domain.Trip trip, DateTime now)
    {
        if (trip.State == TripState.Recovering)
        {
            var rescue = NewSaga(trip, now);
            db.Sagas.Add(rescue);
            if (trip.IsPaymentAuthorized && !string.IsNullOrWhiteSpace(trip.PaymentOperationKey))
            {
                rescue.AuthorizationKey = trip.PaymentOperationKey;
                rescue.AuthorizationResolved = rescue.AuthorizationSucceeded = true;
                rescue.PendingOperationKey = null;
                rescue.DeadlineAt = null;
            }
            else
            {
                // A rescue must never authorize a new payment: the superseded
                // round either had no authorization or has an UNKNOWN outcome.
                // Keep its deterministic identity unresolved so a late result
                // can still settle it, and let the rescue stay RECOVERING until
                // that outcome is conclusive.
                rescue.PendingOperationKey = rescue.AuthorizationKey;
                rescue.DeadlineAt = null;
            }
            return rescue;
        }

        if (trip.State is (TripState.DriverAccepted or TripState.DriverArrived))
        {
            var saga = NewSaga(trip, now);
            db.Sagas.Add(saga);
            if (trip.IsPaymentAuthorized && !string.IsNullOrWhiteSpace(trip.PaymentOperationKey))
            {
                // Legacy authorized Trip: retain the SAME trusted identity.
                saga.AuthorizationKey = trip.PaymentOperationKey;
                saga.AuthorizationResolved = saga.AuthorizationSucceeded = true;
                saga.CurrentStep = "READY_TO_START";
                saga.Status = "SUCCEEDED";
                saga.PendingOperationKey = null;
                saga.DeadlineAt = null;
            }
            else
            {
                EnqueuePayment(db, trip, "AuthorizePayment", saga.AuthorizationKey, null, now);
            }
            return saga;
        }

        if (trip.State is not (TripState.ReadyToStart or TripState.InProgress or TripState.Completed)) return null;

        // Domain authorization evidence is authoritative for these states; a
        // stored authorized Trip without lineage is corrupted, not guessed.
        if (string.IsNullOrWhiteSpace(trip.PaymentOperationKey))
            throw new InvalidOperationException("Authorized Trip must retain payment lineage.");

        var adopted = NewSaga(trip, now);
        adopted.AuthorizationKey = trip.PaymentOperationKey;
        adopted.AuthorizationResolved = adopted.AuthorizationSucceeded = true;
        adopted.CurrentStep = trip.State switch
        {
            TripState.ReadyToStart => "READY_TO_START",
            TripState.InProgress => "IN_PROGRESS",
            _ => "COMPLETED"
        };
        adopted.Status = "SUCCEEDED";
        adopted.PendingOperationKey = null;
        adopted.DeadlineAt = null;
        db.Sagas.Add(adopted);
        return adopted;
    }

    private static TripSaga NewSaga(Domain.Trip trip, DateTime now)
    {
        if (string.IsNullOrWhiteSpace(trip.AssignedDriverId) || trip.ReservationId is not { } reservationId)
            throw new InvalidOperationException("A persisted Trip Saga requires the current Driver reservation lineage.");

        var authorizationKey = OperationKey(trip.TripId, "authorize", trip.MatchingRound);
        return new TripSaga
        {
            SagaId = TripOutboxMessage.Identity(trip.TripId,
                trip.MatchingRound == 0 ? "saga" : $"saga/r{trip.MatchingRound}"),
            TripId = trip.TripId,
            AuthorizationKey = authorizationKey,
            PendingOperationKey = authorizationKey,
            DriverId = trip.AssignedDriverId, ReservationId = reservationId,
            MatchingRound = trip.MatchingRound, CreatedAt = now, UpdatedAt = now, DeadlineAt = now.AddMinutes(2)
        };
    }

    // Highest-round Saga for a Trip. Cancellation uses it only to answer
    // "does this Trip already have durable workflow lineage?".
    public static async Task<TripSaga?> FindAsync(TripDbContext db, Guid tripId, CancellationToken ct) =>
        db.Sagas.Local.Where(x => x.TripId == tripId).OrderByDescending(x => x.MatchingRound).FirstOrDefault()
        ?? await db.Sagas.Where(x => x.TripId == tripId).OrderByDescending(x => x.MatchingRound)
            .FirstOrDefaultAsync(ct);

    public static async Task<TripSaga?> FindAsync(TripDbContext db, Guid tripId, int matchingRound, CancellationToken ct) =>
        db.Sagas.Local.SingleOrDefault(x => x.TripId == tripId && x.MatchingRound == matchingRound)
        ?? await db.Sagas.SingleOrDefaultAsync(x => x.TripId == tripId && x.MatchingRound == matchingRound, ct);

    private static async Task<bool> HasSupersededAuthorizationLineageAsync(
        TripDbContext db, Guid tripId, int matchingRound, CancellationToken ct)
    {
        bool SupersedesCurrentAuthorization(TripSaga saga) => saga.TripId == tripId &&
            saga.MatchingRound < matchingRound && saga.CurrentStep != RescuedStep;

        return db.Sagas.Local.Any(SupersedesCurrentAuthorization) ||
            await db.Sagas.AnyAsync(x => x.TripId == tripId && x.MatchingRound < matchingRound &&
                x.CurrentStep != RescuedStep, ct);
    }

    // Payment facts are routed by operation identity, not by the Trip's current
    // round: a result for a superseded round must settle that round's Saga
    // (usually by void) and must never advance the replacement round.
    private static async Task<TripSaga?> FindByOperationAsync(
        TripDbContext db, Guid tripId, string operationKey, CancellationToken ct) =>
        db.Sagas.Local.Where(x => x.TripId == tripId).OrderByDescending(x => x.MatchingRound).FirstOrDefault(x =>
            x.AuthorizationKey == operationKey || x.CaptureKey == operationKey || x.VoidKey == operationKey)
        ?? await db.Sagas.Where(x => x.TripId == tripId).OrderByDescending(x => x.MatchingRound).FirstOrDefaultAsync(x =>
            x.AuthorizationKey == operationKey || x.CaptureKey == operationKey || x.VoidKey == operationKey, ct);

    private static void EnqueuePayment(TripDbContext db, Domain.Trip trip, string type, string key, string? auth, DateTime now)
    {
        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, type, key, "payment." + type,
            new { trip.TripId, OperationKey = key, trip.Fare.AmountMinor, trip.Fare.Currency, AuthorizationOperationKey = auth },
            now, db.IntegrationCorrelationId, db.IntegrationCausationId));
    }

    private static Task RequireReleaseAsync(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now, CancellationToken ct) =>
        TripCleanupStore.AddAsync(db, trip.TripId, "ReleaseReservation", saga.ReservationId.ToString("D"), saga.DriverId, saga.MatchingRound, now, ct);

    private static async Task RequireVoidAsync(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now, CancellationToken ct)
    {
        saga.VoidKey ??= VoidOperationKey(saga.AuthorizationKey);
        await TripCleanupStore.AddAsync(db, trip.TripId, "VoidAuthorization", saga.AuthorizationKey,
            saga.DriverId, saga.MatchingRound, now, ct);
    }

    public static async Task<string> PaymentAsync(TripDbContext db, Domain.Trip trip,
        MessageEnvelopeV1<JsonElement> envelope, string operationKey, CancellationToken ct)
    {
        var saga = await FindByOperationAsync(db, trip.TripId, operationKey, ct);
        if (saga is null) return "PendingWorkflow"; // legacy facts require explicit reconciliation, not guessed lineage
        var isAuth = operationKey == saga.AuthorizationKey;
        var isCapture = operationKey == saga.CaptureKey;
        var isVoid = operationKey == saga.VoidKey;
        if (!isAuth && !isCapture && !isVoid) return "StaleNoOp";
        var payload = envelope.Payload;
        // The existing C PaymentEventV1 wire contract. Never accept a result
        // for another Trip, fare, operation or envelope under a coincidentally
        // equal key.
        if (!payload.TryGetProperty("tripId", out var tripProperty) || !tripProperty.TryGetGuid(out var payloadTripId) ||
            payloadTripId != trip.TripId ||
            !payload.TryGetProperty("operationKey", out var keyProperty) ||
            keyProperty.ValueKind != JsonValueKind.String || keyProperty.GetString() != operationKey ||
            !payload.TryGetProperty("operationId", out var op) || !op.TryGetGuid(out var operationId) || operationId == Guid.Empty ||
            envelope.AggregateId != operationId.ToString("D") ||
            !payload.TryGetProperty("messageId", out var mid) || !mid.TryGetGuid(out var messageId) || messageId != envelope.MessageId ||
            !payload.TryGetProperty("messageType", out var mt) || (mt.ValueKind != JsonValueKind.String || mt.GetString() != envelope.MessageType) ||
            !payload.TryGetProperty("schemaVersion", out var sv) || !sv.TryGetInt32(out var schema) || schema != 1 ||
            !payload.TryGetProperty("amountMinor", out var amount) || !amount.TryGetInt64(out var minor) || minor != trip.Fare.AmountMinor ||
            !payload.TryGetProperty("currency", out var currency) || (currency.ValueKind != JsonValueKind.String || currency.GetString() != trip.Fare.Currency) ||
            !payload.TryGetProperty("paymentStatus", out var status))
            throw new MessageHandlingException(FailureClass.PermanentSchema);
        var expectedStatus = envelope.MessageType switch
        {
            "PaymentAuthorized" => "AUTHORIZED", "PaymentAuthorizationFailed" => "AUTH_FAILED",
            "PaymentVoided" => "VOIDED", "PaymentCaptured" => "CAPTURED", "PaymentCapturePending" => "CAPTURE_PENDING",
            "PaymentRequiresReview" => "REQUIRES_REVIEW", _ => ""
        };
        if (status.ValueKind != JsonValueKind.String || status.GetString() != expectedStatus) throw new MessageHandlingException(FailureClass.DomainConflict);
        var known = isAuth ? saga.AuthorizationOperationId : isCapture ? saga.CaptureOperationId : saga.VoidOperationId;
        if (known is not null && known != operationId) throw new MessageHandlingException(FailureClass.DomainConflict);
        var now = DateTime.UtcNow;
        if (isAuth && envelope.MessageType is "PaymentAuthorized" or "PaymentAuthorizationFailed" or "PaymentRequiresReview")
        {
            if (saga.AuthorizationResolved)
            {
                // A repeated authoritative outcome is a benign duplicate; a
                // contradictory terminal outcome for the same operation is not.
                var same = envelope.MessageType == "PaymentAuthorized"
                    ? saga.AuthorizationSucceeded
                    : envelope.MessageType == "PaymentAuthorizationFailed" && !saga.AuthorizationSucceeded;
                if (same) return "StaleNoOp";
                throw new MessageHandlingException(FailureClass.DomainConflict);
            }
            if (envelope.MessageType == "PaymentRequiresReview")
            {
                // A repeated review is a pure no-op. Bind the canonical operation
                // identity only when this is the first authoritative fact for it
                // (e.g. after deadline recovery); a duplicate never rebinds.
                if (saga.Status == "REQUIRES_REVIEW")
                {
                    if (saga.AuthorizationOperationId is null) saga.AuthorizationOperationId = operationId;
                    return "StaleNoOp";
                }
                saga.AuthorizationOperationId = operationId;
                saga.Move(saga.CurrentStep, "REQUIRES_REVIEW", operationKey, now, "PAYMENT_REQUIRES_REVIEW");
                return "Applied";
            }
            saga.AuthorizationOperationId = operationId;
            saga.AuthorizationResolved = true;
            saga.AuthorizationSucceeded = envelope.MessageType == "PaymentAuthorized";

            if (saga.CancelRequested || trip.State == TripState.Cancelled)
            {
                if (saga.AuthorizationSucceeded) await RequireVoidAsync(db, trip, saga, now, ct);
                saga.Move(CompensationPending, CompensationPending,
                    saga.AuthorizationSucceeded ? saga.VoidKey : null, now,
                    saga.AuthorizationSucceeded ? "CANCELLED_DURING_AUTH" : "AUTH_FAILED");
                await RequireReleaseAsync(db, trip, saga, now, ct);
                await FinishCompensationAsync(db, trip, saga, now, ct);
                return "Applied";
            }

            if (saga.RescueRequested)
            {
                // The same Trip-level authorization survives rescue. A late
                // success is recorded against the retained old assignment but
                // cannot make it startable; exact release alone opens round + 1.
                if (saga.AuthorizationSucceeded)
                {
                    saga.Move(RescuePending, "PENDING", null, now, "RIDE_RESCUE");
                }
                else
                {
                    saga.Move(RescuePending, "PENDING", null, now,
                        "AUTHORIZATION_FAILED_DURING_RESCUE");
                }
                await TryCompleteRescueAsync(db, trip, saga, now, ct);
                return "Applied";
            }

            if (saga.AuthorizationSucceeded && !saga.CancelRequested &&
                trip.State is (TripState.DriverAccepted or TripState.DriverArrived))
            {
                // Only the exact current assignment may advance to pickup. A
                // mismatched assignment is reconciled for review; compensating
                // here could release a reservation the Saga no longer owns.
                if (trip.ReservationId == saga.ReservationId && trip.AssignedDriverId == saga.DriverId &&
                    trip.MatchingRound == saga.MatchingRound)
                {
                    trip.MarkPaymentAuthorized(saga.DriverId, saga.ReservationId, saga.MatchingRound, operationKey, now);
                    saga.Move("READY_TO_START", "SUCCEEDED", null, now);
                }
                else
                {
                    saga.Move(saga.CurrentStep, "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                        "ASSIGNMENT_LINEAGE_MISMATCH");
                    return "Applied";
                }
            }
            else if (trip.State is TripState.DriverAccepted or TripState.DriverArrived or TripState.Cancelled)
            {
                saga.CancelRequested = true;
                saga.Move(CompensationPending, CompensationPending, null, now,
                    saga.AuthorizationSucceeded ? "CANCELLED_DURING_AUTH" : "AUTH_FAILED");
                await RequireReleaseAsync(db, trip, saga, now, ct);
                await FinishCompensationAsync(db, trip, saga, now, ct);
            }
            else if (trip.State == TripState.Completed)
            {
                // Physical completion precedes the payment result: forward
                // recovery. Success issues the same stable capture key in this
                // transaction; failure becomes observable review, never a void.
                if (!saga.AuthorizationSucceeded)
                {
                    // Keep the authorization key pending: StageAsync sees the
                    // same review step on the same write and does not churn it.
                    saga.Move(saga.CurrentStep, "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                        "AUTHORIZATION_FAILED_BUT_TRIP_COMPLETED");
                    return "Applied";
                }
                if (!string.IsNullOrWhiteSpace(trip.PaymentOperationKey) &&
                    !string.Equals(saga.AuthorizationKey, trip.PaymentOperationKey, StringComparison.Ordinal))
                {
                    saga.Move(saga.CurrentStep, "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                        "AUTHORIZATION_LINEAGE_MISMATCH");
                    return "Applied";
                }
                IssueCapture(db, trip, saga, now);
            }
            else saga.Move(saga.CurrentStep, "REQUIRES_REVIEW", operationKey, now, "ILLEGAL_PAYMENT_STATE");
            return "Applied";
        }
        if (isVoid && envelope.MessageType == "PaymentVoided" && (saga.CancelRequested || saga.RescueRequested))
        {
            if (saga.CurrentStep is CancelledStep or RescuedStep || saga.Status == "COMPENSATED") return "StaleNoOp";
            var cleanup = await db.CleanupIntents.FindAsync([trip.TripId, "VoidAuthorization", saga.AuthorizationKey], ct);
            if (cleanup is null) return "StaleNoOp";
            if (cleanup.ConfirmedAt is not null) return "StaleNoOp";
            saga.VoidOperationId = operationId;
            cleanup.ConfirmedAt = now;
            if (saga.CancelRequested) await FinishCompensationAsync(db, trip, saga, now, ct);
            else if (saga.RescueRequested) await TryCompleteRescueAsync(db, trip, saga, now, ct);
            else await FinishCompensationAsync(db, trip, saga, now, ct);
            return "Applied";
        }
        if (isCapture && trip.State == TripState.Completed &&
            envelope.MessageType is "PaymentCaptured" or "PaymentCapturePending" or "PaymentRequiresReview")
        {
            if (saga.CaptureResolved)
            {
                if (envelope.MessageType == "PaymentCaptured") return "StaleNoOp";
                throw new MessageHandlingException(FailureClass.DomainConflict);
            }
            if (saga.Status == "REQUIRES_REVIEW" && envelope.MessageType != "PaymentCaptured")
            {
                // Recovery already made the unknown capture outcome visible.
                // A repeated pending/review fact must not regress that state or
                // clear its review reason.
                if (saga.CaptureOperationId is null) saga.CaptureOperationId = operationId;
                return "StaleNoOp";
            }
            saga.CaptureOperationId = operationId;
            saga.CaptureResolved = envelope.MessageType == "PaymentCaptured";
            saga.Move(saga.CaptureResolved ? "COMPLETED" : "PAYMENT_CAPTURE_PENDING",
                saga.CaptureResolved ? "SUCCEEDED" : envelope.MessageType == "PaymentRequiresReview" ? "REQUIRES_REVIEW" : "PENDING",
                saga.CaptureResolved ? null : operationKey, now,
                envelope.MessageType == "PaymentRequiresReview" ? "CAPTURE_REQUIRES_REVIEW" : null);
            return "Applied"; // physical Trip remains COMPLETED even when capture fails
        }
        return "StaleNoOp";
    }

    /// <summary>
    /// Exact out-of-order evidence: a DriverReservationReleased receipt for the
    /// same driver and reservation whose Driver revision is not older than the
    /// reserve being applied. The payload is re-read and matched; a receipt for
    /// another reservation never authorizes this transition.
    /// </summary>
    public static async Task<bool> WasExactReleaseObservedAsync(TripDbContext db, Guid tripId, string driverId,
        Guid reservationId, int round, CancellationToken ct)
    {
        // Driver aggregate versions are not comparable across a reserve replay;
        // the exact (trip, driver, reservation, round) identity is the fence.
        var releases = await db.MessageReceipts.AsNoTracking()
            .Where(x => x.TripId == tripId && x.MessageType == "DriverReservationReleased" &&
                x.SourceAggregateId == driverId && x.SourceVersion != null)
            .ToListAsync(ct);
        var json = new JsonSerializerOptions(JsonSerializerDefaults.Web);
        foreach (var receipt in releases)
        {
            try
            {
                var fact = JsonSerializer.Deserialize<TripIntegrationFact>(receipt.Payload, json);
                if (fact is not null && fact.TripId == tripId &&
                    string.Equals(fact.DriverId, driverId, StringComparison.Ordinal) &&
                    fact.ReservationId == reservationId && fact.MatchingRound == round) return true;
            }
            catch (JsonException) { /* Malformed history cannot authorize cleanup. */ }
        }
        return false;
    }

    public static async Task<bool> ReleaseConfirmedAsync(TripDbContext db, Domain.Trip trip,
        string driverId, Guid reservationId, int round, DateTime now, CancellationToken ct)
    {
        var cleanup = await db.CleanupIntents.FindAsync([trip.TripId, "ReleaseReservation", reservationId.ToString("D")], ct);
        if (cleanup is null || cleanup.DriverId != driverId || cleanup.MatchingRound != round) return false;
        var fresh = cleanup.ConfirmedAt is null;
        cleanup.ConfirmedAt ??= now;

        // W11 Ride Rescue: only a conclusive release of the EXACT retained old
        // assignment may open the newer matching round. An UNKNOWN/absent
        // release outcome never reaches this method and therefore leaves the
        // Trip RECOVERING with its matchingRound unchanged (RHI-027).
        if (trip.State == TripState.Recovering &&
            trip.AssignedDriverId == driverId && trip.ReservationId == reservationId &&
            trip.MatchingRound == round)
        {
            var rescueSaga = await FindAsync(db, trip.TripId, round, ct);
            if (rescueSaga is not null) await TryCompleteRescueAsync(db, trip, rescueSaga, now, ct);
            return fresh;
        }

        // Duplicate conclusive evidence for an already-advanced rescue: the
        // replacement round is authoritative, so this is a pure no-op.
        if (trip.State == TripState.Matching && trip.AssignedDriverId is null &&
            trip.ReservationId is null && trip.MatchingRound == round + 1)
            return fresh;

        // A stale/foreign release confirmation for a recovering Trip settles
        // only its own cleanup evidence; it must never conclude the rescue.
        if (trip.State == TripState.Recovering) return fresh;

        var saga = await FindAsync(db, trip.TripId, round, ct);
        if (saga is not null) await FinishCompensationAsync(db, trip, saga, now, ct);
        return fresh;
    }

    // W11 rescue conclusion: the exact release AND (when an authorization
    // succeeded) the exact void must be conclusive. An unresolved authorization
    // outcome keeps the Trip RECOVERING; it never opens a newer round.
    private static async Task TryCompleteRescueAsync(TripDbContext db, Domain.Trip trip, TripSaga saga,
        DateTime now, CancellationToken ct)
    {
        if (!saga.RescueRequested || saga.CurrentStep == RescuedStep || saga.Status == "COMPENSATED") return;
        if (trip.State != TripState.Recovering) return;
        if (!string.Equals(trip.AssignedDriverId, saga.DriverId, StringComparison.Ordinal) ||
            trip.ReservationId != saga.ReservationId || trip.MatchingRound != saga.MatchingRound) return;

        await db.CleanupIntents.Where(x => x.TripId == trip.TripId).LoadAsync(ct);
        var release = db.CleanupIntents.Local.SingleOrDefault(x =>
            x.TripId == trip.TripId && x.Kind == "ReleaseReservation" &&
            x.Identity == saga.ReservationId.ToString("D") &&
            x.DriverId == saga.DriverId && x.MatchingRound == saga.MatchingRound);
        if (release is null || release.ConfirmedAt is null) return;

        if (!saga.AuthorizationResolved)
        {
            // Payment outcome UNKNOWN: remain RECOVERING and reconcile the SAME
            // authorization identity. No round advance. A review that became
            // durable after the bounded wait stays visible.
            saga.Move(RescuePending,
                saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" : "PENDING",
                saga.AuthorizationKey, now, saga.FailureCode ?? "RIDE_RESCUE");
            return;
        }

        if (!saga.AuthorizationSucceeded)
        {
            // One failed authorization is terminal for this Trip logical
            // operation. Do not open another round that would create a second
            // authorize effect under a fresh key.
            trip.FailRescueAfterPaymentFailure(saga.DriverId, saga.ReservationId,
                saga.MatchingRound, now);
            saga.CancelRequested = true;
            saga.Move(CancelledStep, "COMPENSATED", null, now, "AUTH_FAILED_DURING_RESCUE");
            return;
        }

        if (!trip.IsPaymentAuthorized)
            trip.RecordRescuePaymentAuthorization(saga.DriverId, saga.ReservationId,
                saga.MatchingRound, saga.AuthorizationKey, now);
        else if (!string.Equals(trip.PaymentOperationKey, saga.AuthorizationKey, StringComparison.Ordinal))
        {
            saga.Move(RescuePending, "REQUIRES_REVIEW", saga.AuthorizationKey, now,
                "AUTHORIZATION_LINEAGE_MISMATCH");
            return;
        }

        trip.ConcludeRescueRelease(saga.DriverId, saga.ReservationId, saga.MatchingRound, now);
        await StageReplacementAdmissionAsync(db, trip, saga, now, ct);
        // rescue_completed_total is counted by TripRepository once this
        // RESCUED transition is durably committed, never on staging.
        saga.Move(RescuedStep, "SUCCEEDED", null, now, "RIDE_RESCUE");
    }

    /// <summary>
    /// Records the exact replacement authorization and its outbox command in
    /// the same Trip transaction that advances the round. The command is inert
    /// until Matching's explicit replacement switch installs a consumer and a
    /// real authority; publication is retried by the existing Trip outbox.
    /// </summary>
    private static async Task StageReplacementAdmissionAsync(TripDbContext db, Domain.Trip trip,
        TripSaga saga, DateTime now, CancellationToken ct)
    {
        var sourceOperationId = TripReplacementIdentity.SourceOperationId(trip.TripId, saga.ReservationId);
        var admitted = db.ReplacementAdmissions.Local.Any(x => x.TripId == trip.TripId) ||
            await db.ReplacementAdmissions.AsNoTracking().AnyAsync(x => x.TripId == trip.TripId, ct);
        if (!admitted)
        {
            db.ReplacementAdmissions.Add(new TripReplacementAdmission
            {
                TripId = trip.TripId,
                SupersededMatchingRound = saga.MatchingRound,
                NewMatchingRound = trip.MatchingRound,
                DriverId = saga.DriverId,
                ReservationId = saga.ReservationId,
                SourceOperationId = sourceOperationId,
                TripVersion = trip.Version,
                AdmittedAt = now,
            });
        }

        var intent = TripReplacementIdentity.OutboxIntent(saga.ReservationId);
        var messageId = TripOutboxMessage.Identity(trip.TripId, intent);
        var staged = db.Outbox.Local.Any(x => x.MessageId == messageId) ||
            await db.Outbox.AsNoTracking().AnyAsync(x => x.MessageId == messageId, ct);
        if (staged) return;

        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, "RideRequested", intent,
            "matching.ride-requested", new
            {
                TripId = trip.TripId,
                MatchingRound = trip.MatchingRound,
                PickupLatitude = trip.Pickup.Latitude,
                PickupLongitude = trip.Pickup.Longitude,
            }, now, trip.TripId.ToString("D"), sourceOperationId.ToString("D")));
    }

    /// <summary>
    /// Explicit revocation. The authority also re-reads live Trip state, so
    /// this is an auditable narrowing, not the only safety fence.
    /// </summary>
    public static async Task RevokeReplacementAdmissionAsync(TripDbContext db, Guid tripId,
        string reason, DateTime now, CancellationToken ct)
    {
        var admission = db.ReplacementAdmissions.Local.SingleOrDefault(x => x.TripId == tripId) ??
            await db.ReplacementAdmissions.SingleOrDefaultAsync(x => x.TripId == tripId, ct);
        if (admission is null || admission.RevokedAt is not null) return;
        admission.RevokedAt = DateTime.SpecifyKind(now, DateTimeKind.Utc);
        admission.RevokedReason = reason;
    }

    private static async Task FinishCompensationAsync(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now, CancellationToken ct)
    {
        // Terminal Sagas are never moved again by redelivery or repair reads.
        if (saga.CurrentStep is CancelledStep or RescuedStep || saga.Status == "COMPENSATED") return;
        // At/after physical completion there is no compensation pivot: capture
        // and notification failures recover forward, and a completed ride is
        // never voided by a stale release confirmation.
        if (trip.State == TripState.Completed) return;
        if (!saga.CancelRequested || !saga.AuthorizationResolved) return;
        // Include tracked confirmations and unsaved obligations, not only committed rows.
        await db.CleanupIntents.Where(x => x.TripId == trip.TripId).LoadAsync(ct);
        var release = db.CleanupIntents.Local.SingleOrDefault(x =>
            x.TripId == trip.TripId && x.Kind == "ReleaseReservation" &&
            x.MatchingRound == saga.MatchingRound && x.Identity == saga.ReservationId.ToString("D"));
        if (release is null) return;
        // A confirmed Trip authorization can be voided while Driver release is
        // still in flight. Both exact obligations must be confirmed before the
        // compensation is considered complete.
        if (saga.AuthorizationSucceeded && (release.ConfirmedAt is not null || saga.RescueRequested))
            await RequireVoidAsync(db, trip, saga, now, ct);
        var voidIntent = db.CleanupIntents.Local.SingleOrDefault(x =>
            x.TripId == trip.TripId && x.Kind == "VoidAuthorization" &&
            x.Identity == saga.AuthorizationKey);
        if (voidIntent is { ConfirmedAt: null })
        {
            // An already-visible review is not cleared by a duplicate release
            // repair: the void outcome is still unknown until C confirms it.
            saga.Move("PAYMENT_VOID_PENDING",
                saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" : CompensationPending,
                saga.VoidKey, now, saga.FailureCode);
            return;
        }
        if (release.ConfirmedAt is null)
        {
            saga.Move(CompensationPending, CompensationPending, null, now, saga.FailureCode);
            return;
        }
        var stillOwnsCurrentAssignment = trip.AssignedDriverId == saga.DriverId &&
            trip.ReservationId == saga.ReservationId && trip.MatchingRound == saga.MatchingRound;
        if (trip.State is (TripState.DriverAccepted or TripState.DriverArrived) && stillOwnsCurrentAssignment)
            trip.CancelBeforeStart(now);

        // A late result from a superseded assignment may settle this Saga's
        // cleanup, but must never cancel a newer assignment on the same Trip.
        if (trip.State == TripState.Cancelled || !stillOwnsCurrentAssignment)
            saga.Move(CancelledStep, "COMPENSATED", null, now, saga.FailureCode);
    }
}
