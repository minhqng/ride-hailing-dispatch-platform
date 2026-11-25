using System.Diagnostics;
using System.Text.Json;
using Dapper;
using Npgsql;
using Payment.Contracts;
using RideHailing.Messaging;

namespace Payment.Persistence;

public sealed class PaymentOutbox(NpgsqlDataSource source)
{
    // Row lock spans a bounded publish. Concurrent relays skip it; process death rolls it back.
    // A confirm followed by a DB failure intentionally republishes the identical messageId.
    public async Task<bool> DispatchOneAsync(
        Func<MessageEnvelopeV1<PaymentEventV1>, CancellationToken, Task<PublishOutcome>> publish,
        CancellationToken ct, FaultPointProvider? faults = null)
    {
        await using var connection = await source.OpenConnectionAsync(ct);
        await using var tx = await connection.BeginTransactionAsync(ct);
        var row = await connection.QuerySingleOrDefaultAsync<Row>(new CommandDefinition("""
            SELECT message_id AS "MessageId", payload::text AS "Payload", correlation_id AS "CorrelationId",
                causation_id AS "CausationId", trace_parent AS "TraceParent", trace_state AS "TraceState"
            FROM payment_events WHERE sent_at IS NULL AND next_attempt_at <= now()
            ORDER BY created_at,message_id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, transaction: tx, cancellationToken: ct));
        if (row is null) return false;
        var fact = JsonSerializer.Deserialize<PaymentEventV1>(row.Payload, new JsonSerializerOptions(JsonSerializerDefaults.Web))
            ?? throw new InvalidOperationException("Invalid persisted Payment event.");
        var message = new MessageEnvelopeV1<PaymentEventV1>(row.MessageId, fact.MessageType, 1,
            fact.OccurredAt, row.CorrelationId ?? fact.OperationId.ToString("D"), row.CausationId,
            fact.OperationId.ToString("D"), null, fact);
        ActivityContext.TryParse(row.TraceParent, row.TraceState, out var parent);
        using var span = MessagingTrace.Source.StartActivity("payment.outbox", ActivityKind.Internal, parent);
        var started = Stopwatch.GetTimestamp();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        var confirmed = await OutboxDispatch.ConfirmAsync(message, publish, deadline.Token, faults);
        span?.SetTag("payment.outbox.confirmed", confirmed);
        PaymentTelemetry.RecordOutbox(confirmed, Stopwatch.GetElapsedTime(started));
        await connection.ExecuteAsync(new CommandDefinition("""
            UPDATE payment_events SET publish_attempts=publish_attempts+1,
                sent_at=CASE WHEN @Confirmed THEN now() ELSE NULL END,
                next_attempt_at=now()+interval '5 seconds'
            WHERE message_id=@MessageId
            """, new { Confirmed = confirmed, row.MessageId }, tx, cancellationToken: ct));
        await tx.CommitAsync(ct);
        return true;
    }

    private sealed record Row(Guid MessageId, string Payload, string? CorrelationId,
        string? CausationId, string? TraceParent, string? TraceState);
}
