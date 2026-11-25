using System.Diagnostics;
using Payment.Domain;

namespace Payment.Persistence;

/// <summary>Development-only in-memory adapter. Uses the same guarded operation boundary as persistence.</summary>
public sealed class PaymentDatabase
{
    private readonly object _gate = new();
    private readonly Dictionary<string, PaymentOperation> _operations;

    public PaymentDatabase() : this([]) { }
    public PaymentDatabase(IEnumerable<PaymentOperation> operations) =>
        _operations = operations.ToDictionary(x => x.OperationKey, x => x.CopyForUpdate(), StringComparer.Ordinal);

    public PaymentCommandResult Execute(
        string operationKey, Guid tripId, PaymentOperationType operationType,
        long amountMinor, string currency, PaymentProviderMode mode,
        DateTimeOffset now, TimeSpan? delay = null, string? authorizationOperationKey = null)
    {
        var started = Stopwatch.GetTimestamp();
        using var span = PaymentTelemetry.StartCommand(operationType, mode);
        try
        {
            PaymentCommandResult result;
            lock (_gate)
            {
                var proposed = PaymentOperation.Create(operationKey, tripId, operationType, amountMinor, currency, now, authorizationOperationKey);
                if (_operations.TryGetValue(operationKey, out var existing))
                {
                    result = existing.RequestFingerprint != proposed.RequestFingerprint
                        ? Conflict(existing, "IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST")
                        : existing.CurrentResult();
                }
                else
                {
                    var tripOperations = _operations.Values.Where(x => x.TripId == tripId).ToArray();
                    if (tripOperations.Any(x => x.OperationType is PaymentOperationType.Capture or PaymentOperationType.Void))
                        result = Conflict(proposed, "PAYMENT_TERMINAL_OPERATION_EXISTS");
                    else if (operationType == PaymentOperationType.Authorize && tripOperations.Length > 0)
                        result = Conflict(proposed, "PAYMENT_AUTHORIZATION_EXISTS");
                    else if (operationType is PaymentOperationType.Capture or PaymentOperationType.Void &&
                        (authorizationOperationKey is null ||
                         !_operations.TryGetValue(authorizationOperationKey, out var authorization) ||
                         !authorization.Matches(PaymentOperationType.Authorize, tripId, amountMinor, currency) ||
                         authorization.State != PaymentOperationState.Authorized))
                        result = Conflict(proposed, "PAYMENT_NOT_AUTHORIZED");
                    else
                    {
                        proposed.BeginAttempt(now);
                        result = proposed.Execute(mode, now, delay);
                        _operations.Add(operationKey, proposed);
                    }
                }
            }
            PaymentTelemetry.Complete(span, result, mode, operationType, Stopwatch.GetElapsedTime(started));
            return result;
        }
        catch (Exception ex)
        {
            span?.SetStatus(ActivityStatusCode.Error, ex.GetType().Name);
            throw;
        }
    }

    public PaymentCommandResult Retry(string operationKey, PaymentProviderMode mode, DateTimeOffset now, TimeSpan? delay = null)
    {
        var started = Stopwatch.GetTimestamp();
        using var span = PaymentTelemetry.Source.StartActivity("payment.retry", ActivityKind.Internal);
        try
        {
            PaymentCommandResult result;
            PaymentOperationType type;
            lock (_gate)
            {
                if (!_operations.TryGetValue(operationKey, out var operation))
                    throw new KeyNotFoundException("Payment operation not found.");
                type = operation.OperationType;
                result = operation.Execute(mode, now, delay);
            }
            PaymentTelemetry.Complete(span, result, mode, type, Stopwatch.GetElapsedTime(started));
            return result;
        }
        catch (Exception ex)
        {
            span?.SetStatus(ActivityStatusCode.Error, ex.GetType().Name);
            throw;
        }
    }

    private static PaymentCommandResult Conflict(PaymentOperation operation, string code) =>
        new(PaymentCommandDisposition.Conflict, operation.State, operation.Id,
            operation.ProviderEffectOccurred, operation.ProviderEffectId, code);

    public IReadOnlyCollection<PaymentOperation> Snapshot()
    {
        lock (_gate) return _operations.Values.Select(x => x.CopyForUpdate()).ToArray();
    }
}
