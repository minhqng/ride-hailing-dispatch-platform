using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public static class TripWorkflow
{
    private const string CompensationPending = "COMPENSATING";
    private const string CancelledStep = "CANCELLED";

    public static string OperationKey(Guid tripId, string kind) => $"trip:{tripId:N}:{kind}:v1";

    public static string VoidOperationKey(string authorizationKey) => $"{authorizationKey}.void";

    // Called before the authoritative repository SaveChanges. The Trip's OCC
    // guard and Saga StepVersion protect the entire atomic write, including intents.
    public static async Task StageAsync(TripDbContext db, Domain.Trip trip, CancellationToken ct)
    {
        var now = DateTime.UtcNow;
        var saga = await FindAsync(db, trip.TripId, ct) ?? AdoptOrCreate(db, trip, now);
        if (saga is null) return;

        if (trip.State == TripState.Cancelled)
        {
            if (!saga.CancelRequested)
            {
                // Pending stays null unless the authorization outcome is still
                // unknown: a resolved authorization is compensated by void, not
                // by re-sending the authorize command.
                saga.Move(CompensationPending, CompensationPending,
                    saga.AuthorizationResolved ? null : saga.AuthorizationKey, now, "RIDER_CANCELLED");
                saga.CancelRequested = true;
            }
        }
        if (saga.CancelRequested && trip.State is (TripState.Cancelled or TripState.DriverAccepted) &&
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

    // One stable capture identity per Trip: already-issued captures are never
    // re-created, and the command/Intent share the caller's transaction.
    private static void IssueCapture(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now)
    {
        if (saga.CaptureKey is not null) return;
        saga.CaptureKey = OperationKey(trip.TripId, "capture");
        saga.Move("PAYMENT_CAPTURE_PENDING", "PENDING", saga.CaptureKey, now);
        EnqueuePayment(db, trip, "CapturePayment", saga.CaptureKey, saga.AuthorizationKey, now);
    }

    // A Saga is created in the same SaveChanges that first observes a durable
    // workflow step. Trips that reached READY_TO_START/IN_PROGRESS/COMPLETED
    // before Saga persistence existed are adopted with their trusted Payment
    // lineage and no fabricated command.
    private static TripSaga? AdoptOrCreate(TripDbContext db, Domain.Trip trip, DateTime now)
    {
        if (trip.State == TripState.DriverAccepted)
        {
            var saga = NewSaga(trip, now);
            db.Sagas.Add(saga);
            EnqueuePayment(db, trip, "AuthorizePayment", saga.AuthorizationKey, null, now);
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

        return new TripSaga
        {
            SagaId = TripOutboxMessage.Identity(trip.TripId, "saga"), TripId = trip.TripId,
            AuthorizationKey = OperationKey(trip.TripId, "authorize"),
            PendingOperationKey = OperationKey(trip.TripId, "authorize"),
            DriverId = trip.AssignedDriverId, ReservationId = reservationId,
            MatchingRound = trip.MatchingRound, CreatedAt = now, UpdatedAt = now, DeadlineAt = now.AddMinutes(2)
        };
    }

    public static async Task<TripSaga?> FindAsync(TripDbContext db, Guid tripId, CancellationToken ct) =>
        db.Sagas.Local.SingleOrDefault(x => x.TripId == tripId) ?? await db.Sagas.SingleOrDefaultAsync(x => x.TripId == tripId, ct);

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
        var saga = await FindAsync(db, trip.TripId, ct);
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
            if (saga.AuthorizationSucceeded && !saga.CancelRequested && trip.State == TripState.DriverAccepted)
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
            else if (trip.State is TripState.DriverAccepted or TripState.Cancelled)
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
        if (isVoid && envelope.MessageType == "PaymentVoided" && saga.CancelRequested)
        {
            if (saga.CurrentStep == CancelledStep) return "StaleNoOp";
            var cleanup = await db.CleanupIntents.FindAsync([trip.TripId, "VoidAuthorization", saga.AuthorizationKey], ct);
            if (cleanup is null) return "StaleNoOp";
            if (cleanup.ConfirmedAt is not null) return "StaleNoOp";
            saga.VoidOperationId = operationId;
            cleanup.ConfirmedAt = now;
            await FinishCompensationAsync(db, trip, saga, now, ct);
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

    public static async Task<bool> ReleaseConfirmedAsync(TripDbContext db, Domain.Trip trip,
        string driverId, Guid reservationId, int round, DateTime now, CancellationToken ct)
    {
        var cleanup = await db.CleanupIntents.FindAsync([trip.TripId, "ReleaseReservation", reservationId.ToString("D")], ct);
        if (cleanup is null || cleanup.DriverId != driverId || cleanup.MatchingRound != round) return false;
        var fresh = cleanup.ConfirmedAt is null;
        cleanup.ConfirmedAt ??= now;
        var saga = await FindAsync(db, trip.TripId, ct);
        if (saga is not null) await FinishCompensationAsync(db, trip, saga, now, ct);
        return fresh;
    }

    private static async Task FinishCompensationAsync(TripDbContext db, Domain.Trip trip, TripSaga saga, DateTime now, CancellationToken ct)
    {
        // Terminal Sagas are never moved again by redelivery or repair reads.
        if (saga.CurrentStep == CancelledStep || saga.Status == "COMPENSATED") return;
        // At/after physical completion there is no compensation pivot: capture
        // and notification failures recover forward, and a completed ride is
        // never voided by a stale release confirmation.
        if (trip.State == TripState.Completed) return;
        if (!saga.CancelRequested || !saga.AuthorizationResolved) return;
        // Include tracked confirmations and unsaved obligations, not only committed rows.
        await db.CleanupIntents.Where(x => x.TripId == trip.TripId).LoadAsync(ct);
        if (db.CleanupIntents.Local.Any(x => x.TripId == trip.TripId && x.Kind == "ReleaseReservation" && x.ConfirmedAt is null)) return;
        if (saga.AuthorizationSucceeded) await RequireVoidAsync(db, trip, saga, now, ct);
        if (db.CleanupIntents.Local.Any(x => x.TripId == trip.TripId && x.ConfirmedAt is null))
        {
            // An already-visible review is not cleared by a duplicate release
            // repair: the void outcome is still unknown until C confirms it.
            saga.Move("PAYMENT_VOID_PENDING",
                saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" : CompensationPending,
                saga.VoidKey, now, saga.FailureCode);
            return;
        }
        var stillOwnsCurrentAssignment = trip.AssignedDriverId == saga.DriverId &&
            trip.ReservationId == saga.ReservationId && trip.MatchingRound == saga.MatchingRound;
        if (trip.State == TripState.DriverAccepted && stillOwnsCurrentAssignment)
            trip.CancelBeforeStart(now);

        // A late result from a superseded assignment may settle this Saga's
        // cleanup, but must never cancel a newer assignment on the same Trip.
        if (trip.State == TripState.Cancelled || !stillOwnsCurrentAssignment)
            saga.Move(CancelledStep, "COMPENSATED", null, now, saga.FailureCode);
    }
}
