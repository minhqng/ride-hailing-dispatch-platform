using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using Dapper;
using Npgsql;
using RideHailing.Messaging;

namespace Notification;

public sealed class NotificationPipeline(NpgsqlDataSource source)
{
    public async Task<bool> RegisterAsync(string account, Guid installation, string token, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(account) || account.Length > 128 || installation == Guid.Empty ||
            string.IsNullOrWhiteSpace(token) || token.Length > 4096) throw new ArgumentException("Invalid registration.");
        await using var c = await source.OpenConnectionAsync(ct);
        try {
            return await c.ExecuteAsync(new CommandDefinition("""
                INSERT INTO device_registrations(installation_id,account_id,token) VALUES (@installation,@account,@token)
                ON CONFLICT(installation_id) DO UPDATE SET account_id=EXCLUDED.account_id,token=EXCLUDED.token,active=true,updated_at=now()
                WHERE device_registrations.account_id=EXCLUDED.account_id OR NOT device_registrations.active
                """, new { installation, account, token }, cancellationToken: ct)) == 1;
        } catch (PostgresException e) when (e.SqlState == PostgresErrorCodes.UniqueViolation) { return false; }
    }

    public async Task UnregisterAsync(string account, Guid installation, CancellationToken ct)
    {
        await using var c = await source.OpenConnectionAsync(ct);
        await c.ExecuteAsync(new CommandDefinition("UPDATE device_registrations SET active=false,updated_at=now() WHERE installation_id=@installation AND account_id=@account",
            new { installation, account }, cancellationToken: ct));
    }

    public async Task EnqueueAsync(MessageEnvelopeV1<NotificationSignal> message, CancellationToken ct)
    {
        using var span = NotificationTelemetry.Source.StartActivity("notification.intake", ActivityKind.Internal);
        var outcome = "unknown";
        try
        {
            try {
                message.Validate(); message.Payload.Validate();
                if (message.MessageType != "NotificationRequested" || message.MessageId != message.Payload.NotificationId ||
                    message.AggregateId != message.Payload.ResourceId) throw new ArgumentException();
            } catch (ArgumentException) { throw new MessageHandlingException(FailureClass.PermanentSchema); }
            var signal = message.Payload;
            span?.SetTag("notification.event_type", signal.EventType);
            span?.SetTag("notification.resource_type", signal.ResourceType);
            var fingerprint = Convert.ToHexString(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(signal)));
            await using var c = await source.OpenConnectionAsync(ct);
            await using var tx = await c.BeginTransactionAsync(ct);
            var added = await c.ExecuteAsync(new CommandDefinition("""
                INSERT INTO notification_inbox(notification_id,fingerprint) VALUES (@NotificationId,@fingerprint)
                ON CONFLICT(notification_id) DO NOTHING
                """, new { signal.NotificationId, fingerprint }, tx, cancellationToken: ct));
            var original = await c.ExecuteScalarAsync<string>(new CommandDefinition(
                "SELECT fingerprint FROM notification_inbox WHERE notification_id=@NotificationId",
                new { signal.NotificationId }, tx, cancellationToken: ct));
            if (original != fingerprint) throw new MessageHandlingException(FailureClass.DomainConflict);
            if (added == 1)
                await c.ExecuteAsync(new CommandDefinition("""
                    INSERT INTO notification_jobs(notification_id,installation_id,account_id,resource_type,resource_id,event_type)
                    SELECT @NotificationId,installation_id,account_id,@ResourceType,@ResourceId,@EventType
                    FROM device_registrations WHERE active AND account_id=@AccountId
                    """, signal, tx, cancellationToken: ct));
            await tx.CommitAsync(ct);
            if (added == 0) {
                MessagingMetrics.Duplicate.Add(1, new KeyValuePair<string, object?>("messaging.destination.name", "notification.commands.v1"));
                outcome = "duplicate";
            } else outcome = "accepted";
        }
        catch (MessageHandlingException)
        {
            outcome = "rejected";
            span?.SetStatus(ActivityStatusCode.Error, outcome);
            throw;
        }
        catch (Exception ex)
        {
            outcome = "failed";
            span?.SetStatus(ActivityStatusCode.Error, ex.GetType().Name);
            throw;
        }
        finally
        {
            span?.SetTag("notification.intake.outcome", outcome);
            NotificationTelemetry.RecordIntake(outcome);
        }
    }

    public async Task<bool> DeliverOneAsync(INotificationSender sender, CancellationToken ct, FaultPointProvider? faults = null)
    {
        await using var c = await source.OpenConnectionAsync(ct);
        await using var tx = await c.BeginTransactionAsync(ct);
        var job = await c.QuerySingleOrDefaultAsync<Job>(new CommandDefinition("""
            SELECT j.notification_id AS "NotificationId", j.installation_id AS "InstallationId", j.account_id AS "AccountId",
                j.resource_type AS "ResourceType",j.resource_id AS "ResourceId",j.event_type AS "EventType",j.attempts AS "Attempts",
                CASE WHEN d.active AND d.account_id=j.account_id THEN d.token ELSE NULL END AS "Token"
            FROM notification_jobs j JOIN device_registrations d ON d.installation_id=j.installation_id
            WHERE j.state='Pending' AND j.next_attempt_at<=now() ORDER BY j.next_attempt_at
            LIMIT 1 FOR UPDATE OF j SKIP LOCKED
            """, transaction: tx, cancellationToken: ct));
        if (job is null) return false;
        using var span = NotificationTelemetry.Source.StartActivity("notification.deliver", ActivityKind.Internal);
        span?.SetTag("notification.event_type", job.EventType);
        span?.SetTag("notification.resource_type", job.ResourceType);
        span?.SetTag("notification.attempt", job.Attempts + 1);
        var started = Stopwatch.GetTimestamp();
        var outcome = "exception";
        try
        {
            var sendOutcome = SendOutcome.PermanentFailure;
            if (job.Token is not null) {
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
                deadline.CancelAfter(TimeSpan.FromSeconds(10));
                if (faults is not null) await faults.HitAsync(FaultPointProvider.BeforeNotificationSend, deadline.Token);
                try { sendOutcome = await sender.SendAsync(job.Token, new(job.NotificationId, job.AccountId, job.ResourceType, job.ResourceId, job.EventType), deadline.Token); }
                catch (OperationCanceledException) when (!ct.IsCancellationRequested) { sendOutcome = SendOutcome.Retryable; }
            }
            outcome = sendOutcome.ToString();
            if (sendOutcome == SendOutcome.InvalidToken)
                await c.ExecuteAsync(new CommandDefinition("""
                    UPDATE device_registrations SET active=false,updated_at=now()
                    WHERE installation_id=@InstallationId AND account_id=@AccountId AND token=@Token
                    """, job, tx, cancellationToken: ct));
            var state = sendOutcome == SendOutcome.Delivered ? "Delivered" :
                sendOutcome == SendOutcome.Retryable && job.Attempts < 3 ? "Pending" : "PermanentFailure";
            await c.ExecuteAsync(new CommandDefinition("""
                UPDATE notification_jobs SET state=@state,attempts=attempts+1,updated_at=now(),next_attempt_at=now()+interval '30 seconds'
                WHERE notification_id=@NotificationId AND installation_id=@InstallationId
                """, new { state, job.NotificationId, job.InstallationId }, tx, cancellationToken: ct));
            await tx.CommitAsync(ct);
            return true;
        }
        catch (Exception ex)
        {
            span?.SetStatus(ActivityStatusCode.Error, ex.GetType().Name);
            throw;
        }
        finally
        {
            span?.SetTag("notification.delivery.outcome", outcome);
            NotificationTelemetry.RecordDelivery(outcome, Stopwatch.GetElapsedTime(started));
        }
    }

    private sealed record Job(Guid NotificationId, Guid InstallationId, string AccountId, string ResourceType,
        string ResourceId, string EventType, int Attempts, string? Token);
}
