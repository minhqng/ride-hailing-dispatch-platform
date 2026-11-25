using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.DataProtection;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Messaging;
using Trip.Domain;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Messaging;

// Driver/Matching facts follow the canonical assignment contract. Payment facts are
// retained verbatim for workflow reconciliation until expected Saga lineage exists.
// MatchingFailed mirrors the B-W09 Matching outbox payload exactly:
// resultIdentity is the event MessageId and workflowVersion is its AggregateVersion.
public sealed record TripIntegrationFact(Guid TripId, int? MatchingRound = null,
    string? DriverId = null, Guid? ReservationId = null, string? Stage = null,
    string? Status = null, string? OperationKey = null, Guid? ResultIdentity = null,
    long? WorkflowVersion = null, Guid? OperationId = null);

public sealed class TripMessageHandler(DbContextOptions<TripDbContext> options,
    PickupPinProtector? protector = null)
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    // Assignment facts arrive through Messaging in production; this handler
    // therefore owns the same W12 challenge creation/revocation as the command
    // ingress. Tests without a key ring fall back to an ephemeral provider.
    private readonly PickupPinProtector _protector =
        protector ?? new PickupPinProtector(new EphemeralDataProtectionProvider());

    public async Task HandleAsync(MessageEnvelopeV1<JsonElement> envelope, CancellationToken ct)
    {
        TripIntegrationFact fact;
        try
        {
            envelope.Validate();
            fact = envelope.Payload.Deserialize<TripIntegrationFact>(Json) ?? throw new ArgumentException();
            if (fact.TripId == Guid.Empty || envelope.AggregateId.Length > 256 || envelope.CorrelationId.Length > 256 ||
                envelope.CausationId?.Length > 256) throw new ArgumentException();
            if (envelope.MessageType is "DriverReserved" or "DriverAccepted" or "DriverReservationReleased")
            {
                if (envelope.MessageType == "DriverAccepted" && (fact.OperationId is null || fact.OperationId == Guid.Empty))
                    throw new ArgumentException();
                if (fact.MatchingRound is null or < 0 || string.IsNullOrWhiteSpace(fact.DriverId) ||
                    fact.DriverId.Length > 128 || envelope.AggregateId != fact.DriverId || envelope.AggregateVersion is null or < 1 || fact.ReservationId is null || fact.ReservationId == Guid.Empty)
                    throw new ArgumentException();
            }
            else if (envelope.MessageType == "MatchingFailed")
            {
                // B's Matching outbox stores ResultIdentity as the event MessageId
                // and WorkflowVersion as the envelope aggregate version. A payload
                // that cannot prove this binding is rejected before any mutation.
                if (envelope.AggregateId != fact.TripId.ToString("D") || fact.MatchingRound is null or < 0 ||
                    envelope.AggregateVersion is null or < 1 || fact.ResultIdentity is null || fact.ResultIdentity == Guid.Empty ||
                    fact.ResultIdentity != envelope.MessageId || fact.WorkflowVersion != envelope.AggregateVersion)
                    throw new ArgumentException();
            }
            else if (envelope.MessageType == "MatchingProgressed")
            {
                if (envelope.AggregateId != fact.TripId.ToString("D") || fact.MatchingRound is null or < 0 || fact.Stage is not ("S0" or "S1" or "S2") ||
                    fact.Status is not ("OPEN" or "EXHAUSTED" or "UNKNOWN" or "RESERVED") || envelope.AggregateVersion is null or < 1)
                    throw new ArgumentException();
            }
            else if (envelope.MessageType is "PaymentAuthorized" or "PaymentAuthorizationFailed" or
                "PaymentVoided" or "PaymentCaptured" or "PaymentCapturePending" or "PaymentRequiresReview")
            {
                if (string.IsNullOrWhiteSpace(fact.OperationKey) || fact.OperationKey.Length > 128)
                    throw new ArgumentException();
            }
            else throw new ArgumentException();
        }
        catch (Exception ex) when (ex is ArgumentException or JsonException)
        { throw new MessageHandlingException(FailureClass.PermanentSchema); }

        // Canonical JSON preserves every payload field (including future Payment
        // lineage); object property order and whitespace are not business changes.
        var payload = Canonical(envelope.Payload);
        var fingerprint = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(
            $"{envelope.MessageType}|{envelope.AggregateId}|{envelope.AggregateVersion}|{payload}")));
        try
        {
            await using var db = new TripDbContext(options);
            db.IntegrationCorrelationId = envelope.CorrelationId;
            db.IntegrationCausationId = envelope.MessageId.ToString("D");
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            // Claim first: same messageId on different Trips cannot evade dedup.
            var claimed = await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO trip_message_receipts ("MessageId", "TripId", "Fingerprint", "MessageType", "Payload",
                    "CorrelationId", "CausationId", "Outcome", "CommittedAt", "SourceAggregateId", "SourceVersion")
                VALUES ({envelope.MessageId}, {fact.TripId}, {fingerprint}, {envelope.MessageType}, {payload},
                    {envelope.CorrelationId}, {envelope.CausationId}, 'Processing', {DateTime.UtcNow}, {envelope.AggregateId}, {envelope.AggregateVersion})
                ON CONFLICT ("MessageId") DO NOTHING
                """, ct);
            var receipt = await db.MessageReceipts.SingleAsync(x => x.MessageId == envelope.MessageId, ct);
            if (claimed == 0)
            {
                if (receipt.Fingerprint != fingerprint) throw new MessageHandlingException(FailureClass.DomainConflict);
                await tx.CommitAsync(ct);
                return;
            }
            var rows = await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {fact.TripId} FOR UPDATE").ToListAsync(ct);
            var row = rows.SingleOrDefault();
            if (row is null) throw new MessageHandlingException(FailureClass.TransientDependency);
            var trip = TripMapper.ToDomain(row);
            var now = DateTime.UtcNow;
            receipt.Outcome = "StaleNoOp";
            var staleDriverVersion = false;
            if (envelope.MessageType == "DriverReservationReleased" ||
                fact.MatchingRound == trip.MatchingRound && !TripStateRules.IsTerminal(trip.State))
            {
                if (envelope.MessageType.StartsWith("Driver", StringComparison.Ordinal) &&
                    await db.MessageReceipts.AnyAsync(x => x.TripId == fact.TripId && x.MessageType.StartsWith("Driver") &&
                        x.SourceVersion == null && x.MessageId != envelope.MessageId, ct))
                    throw new MessageHandlingException(FailureClass.UnknownSideEffect);
                // Driver source revision is independent of Trip statusVersion.
                // Retain release knowledge even after the assignment pair is cleared:
                // a new transport id cannot replay an older reservation into MATCHING.
                staleDriverVersion = envelope.MessageType.StartsWith("Driver", StringComparison.Ordinal) &&
                    await db.MessageReceipts.AnyAsync(x => x.TripId == fact.TripId &&
                        x.SourceAggregateId == envelope.AggregateId && x.MessageType.StartsWith("Driver") &&
                        (x.Outcome == "Applied" || x.Outcome == "NoOp") &&
                        x.SourceVersion >= envelope.AggregateVersion, ct);
            }
            if (envelope.MessageType.StartsWith("Payment", StringComparison.Ordinal))
            {
                receipt.Outcome = await TripWorkflow.PaymentAsync(db, trip, envelope, fact.OperationKey!, ct);
            }
            else if (envelope.MessageType == "DriverReservationReleased" && !staleDriverVersion &&
                await TripWorkflow.ReleaseConfirmedAsync(db, trip, fact.DriverId!, fact.ReservationId!.Value,
                    fact.MatchingRound!.Value, now, ct))
            {
                receipt.Outcome = "Applied";
            }
            else if (envelope.MessageType == "DriverReserved" && trip.State is TripState.Cancelled or TripState.MatchFailed)
            {
                try
                {
                    await TripCleanupStore.AddAsync(db, fact.TripId, "ReleaseReservation",
                        fact.ReservationId!.Value.ToString("D"), fact.DriverId, fact.MatchingRound!.Value, now, ct);
                }
                catch (InvalidOperationException)
                {
                    // The same reservation identity under different Driver/round
                    // lineage is a contradictory fact, not a new obligation.
                    throw new MessageHandlingException(FailureClass.DomainConflict);
                }
                receipt.Outcome = "CleanupRequired";
            }
            else if (fact.MatchingRound == trip.MatchingRound && !TripStateRules.IsTerminal(trip.State))
            {
                try
                {
                    var applied = false;
                    // Transport order is not guaranteed. A release can arrive
                    // before its reserve; in that case the exact reservation is
                    // recorded and immediately released in this transaction so
                    // the Trip does not remain MATCHING with a terminal
                    // Matching round. The receipt evidence is checked by exact
                    // driver/reservation/round, never by timing.
                    if (staleDriverVersion && envelope.MessageType == "DriverReserved" &&
                        trip.State == TripState.Matching && trip.AssignedDriverId is null &&
                        trip.ReservationId is null &&
                        await TripWorkflow.WasExactReleaseObservedAsync(db, fact.TripId, envelope.AggregateId,
                            fact.ReservationId!.Value, fact.MatchingRound!.Value, ct))
                    {
                        if (trip.RecordDriverReservation(fact.DriverId!, fact.ReservationId!.Value,
                                fact.MatchingRound.Value, now))
                            applied = trip.RescueCount == 0
                                ? trip.ConcludePreAcceptanceRelease(fact.DriverId!, fact.ReservationId!.Value,
                                    fact.MatchingRound.Value, now)
                                : trip.CancelAfterReplacementRelease(fact.DriverId!, fact.ReservationId!.Value,
                                    fact.MatchingRound.Value, now);
                        staleDriverVersion = false;
                    }
                    else if (!staleDriverVersion) applied = envelope.MessageType switch
                    {
                        // While the superseded assignment is RECOVERING, same-round
                        // Driver facts are stale evidence. They must be consumed as
                        // no-ops, never fall through to a state transition (RHI-028).
                        "DriverReserved" when trip.State == TripState.Recovering => false,
                        "DriverReserved" => trip.RecordDriverReservation(fact.DriverId!, fact.ReservationId!.Value, fact.MatchingRound.Value, now),
                        "DriverAccepted" when trip.State == TripState.Recovering => false,
                        "DriverAccepted" when trip.State == TripState.Matching => throw new MessageHandlingException(FailureClass.TransientDependency),
                        "DriverAccepted" => trip.RecordDriverAccepted(fact.DriverId!, fact.ReservationId!.Value, fact.MatchingRound.Value, now),
                        "DriverReservationReleased" when trip.State == TripState.Recovering => false,
                        // A conclusive pre-acceptance release opens a canonical
                        // new round. A released rescue replacement is terminal:
                        // P0 allows one rescue cycle, not unbounded rematches.
                        "DriverReservationReleased" when trip.RescueCount == 0 =>
                            trip.ConcludePreAcceptanceRelease(fact.DriverId!, fact.ReservationId!.Value, fact.MatchingRound.Value, now),
                        "DriverReservationReleased" =>
                            trip.CancelAfterReplacementRelease(fact.DriverId!, fact.ReservationId!.Value, fact.MatchingRound.Value, now),
                        "MatchingProgressed" => trip.RecordMatchingProgress(fact.MatchingRound.Value, fact.Stage!, fact.Status!, envelope.AggregateVersion!.Value, now),
                        // Round equality is checked before this switch. A stale
                        // MatchingFailed therefore records StaleNoOp instead of
                        // terminating a Trip that has advanced to a newer round.
                        // A replacement round that exhausts matching is the
                        // terminal no-replacement Rescue outcome, not MatchFailed:
                        // it must compensate the retained Trip authorization.
                        "MatchingFailed" => trip.RescueCount > 0 && trip.MatchingRound > 0 &&
                            trip.AssignedDriverId is null && trip.ReservationId is null
                                ? trip.CancelAfterRescueNoDriver(now)
                                : trip.MarkMatchingFailed(now),
                        _ => false
                    };
                    receipt.Outcome = staleDriverVersion ? "StaleNoOp" : applied ? "Applied" : "NoOp";
                    // W12: bind one challenge to the new current assignment and
                    // revoke the old context on any release/terminal transition.
                    if (applied && trip.AssignedDriverId is not null && trip.ReservationId is not null &&
                        trip.CurrentPickupChallengeId is null &&
                        (trip.State is TripState.DriverReserved or TripState.DriverAccepted or TripState.ReadyToStart))
                    {
                        var challenge = PickupChallengeFactory.Create(trip, now, _protector);
                        trip.AttachPickupChallenge(challenge.ChallengeId);
                        db.PickupChallenges.Add(challenge);
                    }
                    if (applied && (trip.AssignedDriverId is null || TripStateRules.IsTerminal(trip.State)))
                        PickupChallengeService.RevokeCurrent(db, trip, now);
                }
                catch (InvalidOperationException) { receipt.Outcome = "StateConflict"; }
            }
            // Stage the canonical new-round admission in the same Trip
            // transaction that advanced the round. This covers a normal
            // release and the release-before-reserve ordering; a duplicate
            // fact re-reads state at the same identity and adds no second row.
            if (trip.RescueCount == 0 && trip.State == TripState.Matching &&
                trip.AssignedDriverId is null && trip.ReservationId is null &&
                fact.ReservationId is { } releasedReservation && fact.MatchingRound is { } releasedRound &&
                trip.MatchingRound == releasedRound + 1)
                await TripWorkflow.StageOrdinaryRematchRequestAsync(db, trip, releasedReservation, now, ct);
            // A late reservation for a superseded round (or a different current
            // assignment) is authoritative Driver evidence that a reservation
            // exists outside the Trip's current context. It cannot advance the
            // Trip, but it must be released exactly; stale no-op alone would
            // leave the Driver reserved forever.
            var reservedCurrent = envelope.MessageType == "DriverReserved" &&
                string.Equals(trip.AssignedDriverId, fact.DriverId, StringComparison.Ordinal) &&
                trip.ReservationId == fact.ReservationId && trip.MatchingRound == fact.MatchingRound;
            var releaseObserved = envelope.MessageType == "DriverReserved" && !reservedCurrent &&
                fact.ReservationId is { } observedReservation && fact.MatchingRound is { } observedRound &&
                await TripWorkflow.WasExactReleaseObservedAsync(db, fact.TripId, fact.DriverId!,
                    observedReservation, observedRound, ct);
            if (envelope.MessageType == "DriverReserved" && !reservedCurrent && !releaseObserved &&
                fact.ReservationId is { } staleReservation && fact.MatchingRound is { } staleRound)
            {
                try
                {
                    await TripCleanupStore.AddAsync(db, fact.TripId, "ReleaseReservation",
                        staleReservation.ToString("D"), fact.DriverId, staleRound, now, ct);
                    if (receipt.Outcome is "StaleNoOp" or "NoOp" or "StateConflict")
                        receipt.Outcome = "CleanupRequired";
                }
                catch (InvalidOperationException)
                {
                    throw new MessageHandlingException(FailureClass.DomainConflict);
                }
            }
            // A released rescue replacement terminalizes the Trip; its round
            // may still be PROCESSING if Matching's local RESERVED commit was
            // lost, so the cancellation must also reach Matching. The same
            // applies when the release arrived before its reserve.
            if (trip.State == TripState.Cancelled && trip.RescueCount > 0 &&
                envelope.MessageType is "DriverReservationReleased" or "DriverReserved")
                await TripWorkflow.StageMatchingCancellationRequestAsync(db, trip, now, ct);
            if (trip.MatchingRound > 0 &&
                (trip.AssignedDriverId is not null || TripStateRules.IsTerminal(trip.State)))
                await TripWorkflow.RevokeReplacementAdmissionAsync(db, trip.TripId,
                    trip.AssignedDriverId is not null ? "replacement-reserved" : "trip-terminal",
                    now, ct);
            receipt.CommittedAt = now;
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            // Only now may C's consumer ACK. A lost ACK replays this receipt.
        }
        catch (NpgsqlException ex)
        { throw new MessageHandlingException(ex.IsTransient ? FailureClass.TransientDependency : FailureClass.AuthOrConfiguration); }
    }

    private static string Canonical(JsonElement element) => element.ValueKind switch
    {
        JsonValueKind.Object => "{" + string.Join(",", element.EnumerateObject().OrderBy(x => x.Name, StringComparer.Ordinal)
            .Select(x => JsonSerializer.Serialize(x.Name) + ":" + Canonical(x.Value))) + "}",
        JsonValueKind.Array => "[" + string.Join(",", element.EnumerateArray().Select(Canonical)) + "]",
        _ => element.GetRawText()
    };
}
