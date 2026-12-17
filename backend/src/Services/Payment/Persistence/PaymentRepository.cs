using RideHailing.Messaging;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using Payment.Contracts;
using Dapper;
using Npgsql;
using Payment.Domain;

namespace Payment.Persistence;

public sealed class PaymentRepository(NpgsqlDataSource dataSource, FaultPointProvider? faults = null)
{
    private const string Columns = """
        id, operation_key AS "OperationKey", trip_id AS "TripId",
        operation_type AS "OperationType", amount_minor AS "AmountMinor", currency,
        attempt_count AS "AttemptCount", request_fingerprint AS "RequestFingerprint", authorization_operation_key AS "AuthorizationOperationKey", state,
        provider_effect_id AS "ProviderEffectId", provider_error_code AS "ProviderErrorCode", created_at AS "CreatedAt", updated_at AS "UpdatedAt"
        """;

    public async Task<PaymentCommandResult> ExecuteAsync(
        string operationKey, Guid tripId, PaymentOperationType type, long amountMinor,
        string currency, PaymentProviderMode mode, DateTimeOffset now, TimeSpan? delay = null,
        string? authorizationOperationKey = null, CancellationToken cancellationToken = default)
        => await ExecuteCoreAsync(operationKey, tripId, type, amountMinor, currency, mode, now, delay,
            authorizationOperationKey, false, cancellationToken);

    public Task<PaymentCommandResult> ExecuteMessageAsync(MessageEnvelopeV1<PaymentMessage> message,
        PaymentOperationType type, CancellationToken ct)
    {
        var request = message.Payload;
        return ExecuteCoreAsync(request.OperationKey, request.TripId, type, request.AmountMinor,
            request.Currency, PaymentProviderMode.Success, DateTimeOffset.UtcNow, null,
            request.AuthorizationOperationKey, false, ct, message);
    }

    public async Task<PaymentCommandResult?> RetryAsync(string operationKey, PaymentProviderMode mode,
        CancellationToken cancellationToken = default)
    {
        var operation = await GetAsync(operationKey, cancellationToken);
        if (operation is null) return null;
        return await ExecuteCoreAsync(operationKey, operation.TripId, operation.OperationType,
            operation.AmountMinor, operation.Currency, mode, DateTimeOffset.UtcNow, null,
            operation.AuthorizationOperationKey, true, cancellationToken);
    }

    public async Task<PaymentReconciliation> ReconcileAsync(string operationKey, CancellationToken cancellationToken = default)
    {
        using var span = PaymentTelemetry.Source.StartActivity("payment.reconcile", ActivityKind.Internal);
        var operation = await GetAsync(operationKey, cancellationToken);
        var outcome = operation is null ? "NOT_FOUND" : operation.State switch
        {
            PaymentOperationState.Authorized => "AUTHORIZED", PaymentOperationState.AuthFailed => "DECLINED",
            PaymentOperationState.Captured => "CAPTURED", PaymentOperationState.Voided => "VOIDED",
            PaymentOperationState.RequiresReview => "REQUIRES_REVIEW", _ => "PENDING"
        };
        span?.SetTag("payment.reconcile.outcome", outcome);
        PaymentTelemetry.Reconciliations.Add(1,
            new KeyValuePair<string, object?>("payment.reconcile.outcome", outcome));
        return new(operationKey, outcome, operation?.CurrentResult());
    }

    private async Task<PaymentCommandResult> ExecuteCoreAsync(string operationKey, Guid tripId,
        PaymentOperationType type, long amountMinor, string currency, PaymentProviderMode mode,
        DateTimeOffset now, TimeSpan? delay, string? authorizationOperationKey, bool retry,
        CancellationToken cancellationToken, MessageEnvelopeV1<PaymentMessage>? message = null)
    {
        var started = Stopwatch.GetTimestamp();
        using var span = PaymentTelemetry.StartCommand(type, mode);
        try
        {
            var result = await ExecuteCoreTrackedAsync(operationKey, tripId, type, amountMinor, currency, mode,
                now, delay, authorizationOperationKey, retry, cancellationToken, message);
            PaymentTelemetry.Complete(span, result, mode, type, Stopwatch.GetElapsedTime(started));
            return result;
        }
        catch (Exception ex)
        {
            span?.SetStatus(ActivityStatusCode.Error, ex.GetType().Name);
            throw;
        }
    }

    private async Task<PaymentCommandResult> ExecuteCoreTrackedAsync(string operationKey, Guid tripId,
        PaymentOperationType type, long amountMinor, string currency, PaymentProviderMode mode,
        DateTimeOffset now, TimeSpan? delay, string? authorizationOperationKey, bool retry,
        CancellationToken cancellationToken, MessageEnvelopeV1<PaymentMessage>? message = null)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(cancellationToken);
        // The simulator serializes its small operation ledger across processes. The lock,
        // state, and simulated provider result share one PostgreSQL transaction.
        await connection.ExecuteAsync(new CommandDefinition("SELECT pg_advisory_xact_lock(74004001)",
            transaction: transaction, cancellationToken: cancellationToken));
        var rows = await connection.QueryAsync<PaymentOperationRow>(new CommandDefinition(
            $"SELECT {Columns} FROM payment_operations WHERE trip_id=@TripId OR operation_key=@OperationKey",
            new { TripId = tripId, OperationKey = operationKey }, transaction, cancellationToken: cancellationToken));
        var fingerprint = message is null ? null : Convert.ToHexString(SHA256.HashData(
            JsonSerializer.SerializeToUtf8Bytes(new { message.MessageType, message.AggregateId, message.AggregateVersion, message.Payload })));
        if (message is not null)
        {
            var saved = await connection.QuerySingleOrDefaultAsync<string>(new CommandDefinition(
                "SELECT fingerprint FROM processed_messages WHERE consumer='payment.commands.v1' AND message_id=@Id",
                new { Id = message.MessageId }, transaction, cancellationToken: cancellationToken));
            if (saved is not null)
            {
                if (saved != fingerprint) throw new MessageHandlingException(FailureClass.DomainConflict);
                var existing = rows.Single(x => x.OperationKey == operationKey).ToDomain().CurrentResult();
                await transaction.CommitAsync(cancellationToken);
                MessagingMetrics.Duplicate.Add(1);
                return existing;
            }
        }
        var ledger = new PaymentDatabase(rows.Select(x => x.ToDomain()));
        var result = retry ? ledger.Retry(operationKey, mode, now, delay)
            : ledger.Execute(operationKey, tripId, type, amountMinor, currency, mode, now, delay, authorizationOperationKey);
        if (result.Disposition != PaymentCommandDisposition.Conflict)
        {
            var operation = ledger.Snapshot().Single(x => x.OperationKey == operationKey);
            await connection.ExecuteAsync(new CommandDefinition("""
                INSERT INTO payment_operations
                    (id,operation_key,trip_id,operation_type,amount_minor,currency,request_fingerprint,authorization_operation_key,state,provider_effect_id,provider_error_code,attempt_count,created_at,updated_at)
                VALUES (@Id,@OperationKey,@TripId,@OperationType,@AmountMinor,@Currency,@RequestFingerprint,@AuthorizationOperationKey,@State,@ProviderEffectId,@ProviderErrorCode,@AttemptCount,@CreatedAt,@UpdatedAt)
                ON CONFLICT (operation_key) DO UPDATE SET
                    attempt_count=EXCLUDED.attempt_count, state=EXCLUDED.state, provider_effect_id=EXCLUDED.provider_effect_id, provider_error_code=EXCLUDED.provider_error_code, updated_at=EXCLUDED.updated_at
                """, new { operation.Id, operation.OperationKey, operation.TripId,
                    OperationType = operation.OperationType.ToString(), operation.AmountMinor, operation.Currency,
                    operation.RequestFingerprint, operation.AuthorizationOperationKey, State = operation.State.ToString(), operation.ProviderEffectId, operation.ProviderErrorCode,
                    operation.AttemptCount, operation.CreatedAt, operation.UpdatedAt }, transaction, cancellationToken: cancellationToken));
            if (PaymentEventV1.From(operation) is { } paymentEvent)
                await connection.ExecuteAsync(new CommandDefinition("""
                    INSERT INTO payment_events(message_id, operation_id, message_type, payload, created_at, correlation_id, causation_id, trace_parent, trace_state)
                    VALUES (@MessageId, @OperationId, @MessageType, CAST(@Payload AS jsonb), @OccurredAt, @CorrelationId, @CausationId, @TraceParent, @TraceState)
                    ON CONFLICT (message_id) DO NOTHING
                    """, new { paymentEvent.MessageId, paymentEvent.OperationId, paymentEvent.MessageType,
                        Payload = JsonSerializer.Serialize(paymentEvent, new JsonSerializerOptions(JsonSerializerDefaults.Web)),
                        paymentEvent.OccurredAt,
                        CorrelationId = message?.CorrelationId ?? operation.Id.ToString("D"),
                        CausationId = message?.MessageId.ToString("D"),
                        TraceParent = System.Diagnostics.Activity.Current?.Id,
                        TraceState = System.Diagnostics.Activity.Current?.TraceStateString }, transaction, cancellationToken: cancellationToken));
        }
        if (message is not null)
        {
            if (result.Disposition == PaymentCommandDisposition.Conflict)
                throw new MessageHandlingException(FailureClass.DomainConflict);
            await connection.ExecuteAsync(new CommandDefinition("""
                INSERT INTO processed_messages(consumer,message_id,fingerprint,operation_key,correlation_id,causation_id,committed_at)
                VALUES ('payment.commands.v1',@MessageId,@Fingerprint,@OperationKey,@CorrelationId,@CausationId,@Now)
                """, new { message.MessageId, Fingerprint = fingerprint, OperationKey = operationKey,
                    message.CorrelationId, message.CausationId, Now = now }, transaction, cancellationToken: cancellationToken));
        }
        await transaction.CommitAsync(cancellationToken);
        if (faults is not null) await faults.HitAsync(FaultPointProvider.AfterPaymentEffect, cancellationToken);
        return result;
    }

    public async Task<PaymentOperation?> GetAsync(string operationKey, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        var row = await connection.QuerySingleOrDefaultAsync<PaymentOperationRow>(new CommandDefinition(
            $"SELECT {Columns} FROM payment_operations WHERE operation_key=@OperationKey",
            new { OperationKey = operationKey }, cancellationToken: cancellationToken));
        return row?.ToDomain();
    }

    public async Task<IReadOnlyCollection<PaymentOperation>> ListAsync(CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        var rows = await connection.QueryAsync<PaymentOperationRow>(new CommandDefinition(
            $"SELECT {Columns} FROM payment_operations ORDER BY created_at", cancellationToken: cancellationToken));
        return rows.Select(x => x.ToDomain()).ToArray();
    }

    private sealed class PaymentOperationRow
    {
        public int AttemptCount { get; init; }
        public Guid Id { get; init; }
        public string OperationKey { get; init; } = string.Empty;
        public Guid TripId { get; init; }
        public string OperationType { get; init; } = string.Empty;
        public long AmountMinor { get; init; }
        public string Currency { get; init; } = string.Empty;
        public string? AuthorizationOperationKey { get; init; }
        public string RequestFingerprint { get; init; } = string.Empty;
        public string State { get; init; } = string.Empty;
        public string? ProviderErrorCode { get; init; }
        public Guid? ProviderEffectId { get; init; }
        public DateTimeOffset CreatedAt { get; init; }
        public DateTimeOffset UpdatedAt { get; init; }

        public PaymentOperation ToDomain()
        {
            var operation = PaymentOperation.Rehydrate(
                Id, OperationKey, TripId,
                Enum.Parse<PaymentOperationType>(OperationType, ignoreCase: true),
                AmountMinor, Currency,
                Enum.Parse<PaymentOperationState>(State, ignoreCase: true),
                ProviderEffectId, CreatedAt, UpdatedAt, AuthorizationOperationKey, ProviderErrorCode, AttemptCount);
            if (operation.RequestFingerprint != RequestFingerprint)
                throw new InvalidOperationException("Persisted Payment request fingerprint does not match the operation fields.");
            return operation;
        }
    }
}
