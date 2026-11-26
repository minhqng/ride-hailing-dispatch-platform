using System.Text.Json;
using RideHailing.Messaging;
using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public sealed class TripWorkflowRecovery(DbContextOptions<TripDbContext> options)
{
    // Reconcile only durable Trip-owned evidence. Row locks serialize this
    // repair with cancellation and message handling; no remote call occurs here.
    public async Task<int> ReconcileAsync(CancellationToken ct = default)
    {
        await using var db = new TripDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        var rows = await db.Trips.FromSqlRaw("""
            SELECT t.* FROM trips t
            WHERE (t.state IN ('DRIVER_ACCEPTED', 'DRIVER_ARRIVED', 'READY_TO_START', 'IN_PROGRESS', 'COMPLETED')
                AND NOT EXISTS (SELECT 1 FROM trip_sagas s WHERE s."TripId" = t.trip_id))
                OR EXISTS (SELECT 1 FROM trip_cleanup_intents c WHERE c."TripId" = t.trip_id
                    AND c."ExecutorState" = 2 AND c."CompletedUtc" IS NOT NULL AND c."ConfirmedAt" IS NULL)
                OR (EXISTS (SELECT 1 FROM trip_sagas s WHERE s."TripId" = t.trip_id)
                    AND EXISTS (SELECT 1 FROM trip_message_receipts r WHERE r."TripId" = t.trip_id AND r."Outcome" = 'PendingWorkflow'))
            ORDER BY t.trip_id LIMIT 50 FOR UPDATE OF t SKIP LOCKED
            """).ToListAsync(ct);
        foreach (var row in rows)
        {
            var completed = await db.CleanupIntents.Where(x => x.TripId == row.TripId &&
                x.ExecutorState == TripCleanupExecutionState.Completed && x.CompletedUtc != null && x.ConfirmedAt == null)
                .ToListAsync(ct);
            foreach (var cleanup in completed) cleanup.ConfirmedAt = cleanup.CompletedUtc;
            var trip = TripMapper.ToDomain(row);
            await TripWorkflow.StageAsync(db, trip, ct);
            var receipts = await db.MessageReceipts.Where(x => x.TripId == row.TripId && x.Outcome == "PendingWorkflow")
                .OrderBy(x => x.CommittedAt).ThenBy(x => x.MessageId).ToListAsync(ct);
            foreach (var receipt in receipts)
            {
                var payload = JsonSerializer.Deserialize<JsonElement>(receipt.Payload);
                var envelope = new MessageEnvelopeV1<JsonElement>(receipt.MessageId, receipt.MessageType, 1,
                    receipt.CommittedAt, receipt.CorrelationId, receipt.CausationId, receipt.SourceAggregateId!,
                    receipt.SourceVersion, payload);
                if (!payload.TryGetProperty("operationKey", out var key) || key.ValueKind != JsonValueKind.String)
                    throw new MessageHandlingException(FailureClass.PermanentSchema);
                db.IntegrationCorrelationId = receipt.CorrelationId;
                db.IntegrationCausationId = receipt.MessageId.ToString("D");
                receipt.Outcome = await TripWorkflow.PaymentAsync(db, trip, envelope, key.GetString()!, ct);
            }
            await new TripRepository(db).SaveAsync(trip, ct);
        }
        await tx.CommitAsync(ct);
        return rows.Count;
    }

    // No timeout is treated as payment failure/release success. A bounded wait
    // becomes durable, observable review with the SAME pending operation key.
    // Late authoritative replies still settle that operation normally.
    public async Task<int> MarkOverdueAsync(DateTime now, CancellationToken ct = default)
    {
        await using var db = new TripDbContext(options);
        return await db.Sagas.Where(x => (x.Status == "PENDING" || x.Status == "COMPENSATING") && x.DeadlineAt <= now)
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.Status, "REQUIRES_REVIEW")
                // Keep a more specific known failure (e.g. AUTH_FAILED) instead of
                // overwriting all review displays with the generic timeout code.
                .SetProperty(x => x.FailureCode, x => x.FailureCode ?? "DEADLINE_OUTCOME_UNKNOWN")
                .SetProperty(x => x.DeadlineAt, (DateTime?)null)
                .SetProperty(x => x.StepVersion, x => x.StepVersion + 1)
                .SetProperty(x => x.UpdatedAt, now), ct);
    }
}
