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
        lock (_gate)
        {
            var proposed = PaymentOperation.Create(operationKey, tripId, operationType, amountMinor, currency, now, authorizationOperationKey);
            if (_operations.TryGetValue(operationKey, out var existing))
            {
                if (existing.RequestFingerprint != proposed.RequestFingerprint)
                    return Conflict(existing, "IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST");
                return existing.CurrentResult();
            }
            var tripOperations = _operations.Values.Where(x => x.TripId == tripId).ToArray();
            if (tripOperations.Any(x => x.OperationType is PaymentOperationType.Capture or PaymentOperationType.Void))
                return Conflict(proposed, "PAYMENT_TERMINAL_OPERATION_EXISTS");
            if (operationType == PaymentOperationType.Authorize && tripOperations.Length > 0)
                return Conflict(proposed, "PAYMENT_AUTHORIZATION_EXISTS");
            if (operationType is PaymentOperationType.Capture or PaymentOperationType.Void &&
                (authorizationOperationKey is null ||
                 !_operations.TryGetValue(authorizationOperationKey, out var authorization) ||
                 !authorization.Matches(PaymentOperationType.Authorize, tripId, amountMinor, currency) ||
                 authorization.State != PaymentOperationState.Authorized))
                return Conflict(proposed, "PAYMENT_NOT_AUTHORIZED");

            proposed.BeginAttempt(now);
            var result = proposed.Execute(mode, now, delay);
            _operations.Add(operationKey, proposed);
            return result;
        }
    }

    public PaymentCommandResult Retry(string operationKey, PaymentProviderMode mode, DateTimeOffset now, TimeSpan? delay = null)
    {
        lock (_gate)
        {
            if (!_operations.TryGetValue(operationKey, out var operation))
                throw new KeyNotFoundException("Payment operation not found.");
            return operation.Execute(mode, now, delay);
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
