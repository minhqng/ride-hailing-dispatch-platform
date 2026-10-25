using System.Diagnostics;
using System.Diagnostics.Metrics;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Infrastructure.Persistence;

namespace Trip.Messaging;

public sealed record TripOutboxHealth(long PendingCount, double OldestPendingAgeSeconds, long AttemptCount, long FailedCount);

public sealed class TripOutbox(DbContextOptions<TripDbContext> options,
    ILogger<TripOutbox>? logger = null)
{
    public const string BeforePublish = "Trip.AfterCommitBeforePublish";
    private static readonly Meter Meter = new("RideHailing.Trip.Outbox", "1.0.0");
    private static readonly Counter<long> Attempts = Meter.CreateCounter<long>("trip.outbox.publish.attempts");
    private static readonly Counter<long> Failures = Meter.CreateCounter<long>("trip.outbox.publish.failures");

    public async Task<TripOutboxHealth> InspectAsync(CancellationToken ct = default)
    {
        await using var db = new TripDbContext(options);
        var pending = db.Outbox.Where(x => x.Status == "PENDING");
        var oldest = await pending.MinAsync(x => (DateTime?)x.OccurredAt, ct);
        return new(await pending.LongCountAsync(ct), oldest is null ? 0 : Math.Max(0, (DateTime.UtcNow - oldest.Value).TotalSeconds),
            await db.Outbox.SumAsync(x => (long)x.AttemptCount, ct),
            await pending.LongCountAsync(x => x.LastError != null, ct));
    }

    public async Task<bool> DispatchOneAsync(
        Func<string, string, MessageEnvelopeV1<JsonElement>, CancellationToken, Task<PublishOutcome>> publish,
        CancellationToken ct = default, FaultPointProvider? faults = null)
    {
        await using var db = new TripDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        var now = DateTime.UtcNow;
        var rows = await db.Outbox.FromSqlInterpolated($"""
            SELECT * FROM trip_outbox WHERE "Status" = 'PENDING' AND "NextAttemptAt" <= {now}
            ORDER BY "OccurredAt", "MessageId" FOR UPDATE SKIP LOCKED LIMIT 1
            """).ToListAsync(ct);
        var row = rows.SingleOrDefault();
        if (row is null) return false;
        if (TripLegacyReleaseOutbox.IsObsolete(row))
        {
            // Retired unroutable release command: settle its compatibility
            // status without publishing or touching the durable obligation.
            await TripLegacyReleaseOutbox.ApplyAsync(db, row, now, ct);
            var quarantined = row.Status == TripLegacyReleaseOutbox.QuarantinedStatus;
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
            // Only after the row durably leaves PENDING: one warning per
            // quarantined row, never a log storm from a failing transaction.
            if (quarantined)
                logger?.LogWarning(
                    "Trip legacy release command quarantined: message {MessageId}, trip {TripId}, reason {Reason}. It will not be published or retried; reconcile the durable obligation.",
                    row.MessageId, row.AggregateId, row.LastError);
            return true;
        }
        if (faults is not null) await faults.HitAsync(BeforePublish, ct);
        var headers = JsonSerializer.Deserialize<Dictionary<string, string>>(row.Headers)!;
        using var activity = new Activity("trip.outbox.publish");
        if (headers.TryGetValue("traceparent", out var parent)) activity.SetParentId(parent);
        if (headers.TryGetValue("tracestate", out var state)) activity.TraceStateString = state;
        activity.Start();
        var message = new MessageEnvelopeV1<JsonElement>(row.MessageId, row.MessageType, row.SchemaVersion,
            row.OccurredAt, row.CorrelationId, row.CausationId, row.AggregateId.ToString("D"), row.AggregateVersion,
            JsonSerializer.Deserialize<JsonElement>(row.Payload));
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(10));
        PublishOutcome outcome = PublishOutcome.Unknown;
        var confirmed = await OutboxDispatch.ConfirmAsync(message, async (m, token) =>
        {
            try { return outcome = await publish(row.Exchange, row.RoutingKey, m, token); }
            catch (Exception ex) when (ex is IOException || ex is OperationCanceledException && !ct.IsCancellationRequested)
            { return outcome = PublishOutcome.Unknown; }
        }, timeout.Token, faults);
        // Canonical W11 window: a positive broker confirm happened, but the
        // durable mark-sent transition has not committed. Failing here leaves
        // the row PENDING and forces an identical republish after restart.
        if (confirmed && faults is not null)
            await faults.HitAsync(FaultPointProvider.OutboxAfterPublishBeforeMark, ct);
        row.AttemptCount++;
        Attempts.Add(1);
        row.LastError = confirmed ? null : outcome.ToString();
        if (confirmed) { row.Status = "PUBLISHED"; row.PublishedAt = DateTime.UtcNow; }
        else { Failures.Add(1); row.NextAttemptAt = DateTime.UtcNow.AddSeconds(Math.Min(60, 5 * row.AttemptCount)); }
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return true;
    }
}
