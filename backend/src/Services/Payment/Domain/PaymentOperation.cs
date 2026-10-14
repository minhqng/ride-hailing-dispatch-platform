using System.Security.Cryptography;
using System.Text;

namespace Payment.Domain;

/// <summary>
/// Payment-owned logical operation. Construction and state are private so
/// callers cannot bypass transition guards with object initializers.
/// </summary>
public sealed class PaymentOperation
{
    private PaymentOperation() { }


    public const int MaxCaptureAttempts = 3;
    public const int MaxAuthorizeAttempts = 3;
    public int AttemptCount { get; private set; }
    public Guid Id { get; private set; }
    public string OperationKey { get; private set; } = string.Empty;
    public Guid TripId { get; private set; }
    public PaymentOperationType OperationType { get; private set; }
    public string? AuthorizationOperationKey { get; private set; }
    public string RequestFingerprint { get; private set; } = string.Empty;
    public long AmountMinor { get; private set; }
    public string Currency { get; private set; } = string.Empty;
    public PaymentOperationState State { get; private set; }
    public string? ProviderErrorCode { get; private set; }
    public Guid? ProviderEffectId { get; private set; }
    public DateTimeOffset CreatedAt { get; private set; }
    public DateTimeOffset UpdatedAt { get; private set; }

    public bool ProviderEffectOccurred => ProviderEffectId.HasValue;

    public static PaymentOperation Create(
        string operationKey,
        Guid tripId,
        PaymentOperationType operationType,
        long amountMinor,
        string currency,
        DateTimeOffset now, string? authorizationOperationKey = null)
    {
        if (string.IsNullOrWhiteSpace(operationKey))
            throw new ArgumentException("Operation key is required.", nameof(operationKey));
        if (tripId == Guid.Empty)
            throw new ArgumentException("Trip ID is required.", nameof(tripId));
        if (amountMinor <= 0)
            throw new ArgumentOutOfRangeException(nameof(amountMinor));
        if (!Enum.IsDefined(operationType))
            throw new ArgumentOutOfRangeException(nameof(operationType));
        if (string.IsNullOrWhiteSpace(currency) || currency.Length != 3 || currency.Any(c => !char.IsAsciiLetter(c)))
            throw new ArgumentException("Currency must be a three-letter code.", nameof(currency));

        var op = new PaymentOperation
        {
            Id = Guid.NewGuid(),
            OperationKey = operationKey,
            TripId = tripId,
            OperationType = operationType,
            AmountMinor = amountMinor,
            Currency = currency.ToUpperInvariant(),
            AuthorizationOperationKey = authorizationOperationKey,
            State = PaymentOperationState.NotStarted,
            CreatedAt = now,
            UpdatedAt = now
        };
        op.RequestFingerprint = Fingerprint(tripId, operationType, amountMinor, op.Currency, authorizationOperationKey);
        return op;
    }

    public static PaymentOperation Rehydrate(
        Guid id, string operationKey, Guid tripId, PaymentOperationType operationType,
        long amountMinor, string currency, PaymentOperationState state,
        Guid? providerEffectId, DateTimeOffset createdAt, DateTimeOffset updatedAt, string? authorizationOperationKey = null, string? providerErrorCode = null, int attemptCount = 0)
    {
        var op = Create(operationKey, tripId, operationType, amountMinor, currency, createdAt, authorizationOperationKey);
        if (id == Guid.Empty || updatedAt < createdAt)
            throw new ArgumentException("Invalid persisted payment operation identity/timestamps.");
        if (!Enum.IsDefined(state))
            throw new ArgumentOutOfRangeException(nameof(state));
        var stateCompatible = operationType switch
        {
            PaymentOperationType.Authorize => state is PaymentOperationState.NotStarted or PaymentOperationState.Authorizing or PaymentOperationState.Authorized or PaymentOperationState.AuthFailed or PaymentOperationState.RequiresReview,
            PaymentOperationType.Capture => state is PaymentOperationState.NotStarted or PaymentOperationState.Capturing or PaymentOperationState.Captured or PaymentOperationState.CapturePending or PaymentOperationState.RequiresReview,
            PaymentOperationType.Void => state is PaymentOperationState.NotStarted or PaymentOperationState.Voided or PaymentOperationState.RequiresReview,
            _ => false
        };
        if (!stateCompatible)
            throw new ArgumentException("Persisted state is incompatible with the operation type.");
        var effectRequired = state is PaymentOperationState.Authorized or PaymentOperationState.Captured or PaymentOperationState.Voided;
        if (effectRequired != providerEffectId.HasValue)
            throw new ArgumentException("Provider effect identity is inconsistent with the payment state.");
        if (attemptCount < 0) throw new ArgumentOutOfRangeException(nameof(attemptCount));
        op.AttemptCount = attemptCount;
        op.Id = id;
        op.State = state;
        op.ProviderEffectId = providerEffectId;
        op.ProviderErrorCode = providerErrorCode;
        op.UpdatedAt = updatedAt;
        return op;
    }

    public bool Matches(PaymentOperationType type, Guid tripId, long amountMinor, string currency) =>
        OperationType == type && TripId == tripId && AmountMinor == amountMinor &&
        Currency == currency.ToUpperInvariant();

    public bool MatchesRequest(Guid tripId, PaymentOperationType type, long amountMinor, string currency) =>
        RequestFingerprint == Fingerprint(tripId, type, amountMinor, currency, AuthorizationOperationKey);

    public PaymentOperation CopyForUpdate() => Rehydrate(Id, OperationKey, TripId, OperationType,
        AmountMinor, Currency, State, ProviderEffectId, CreatedAt, UpdatedAt, AuthorizationOperationKey, ProviderErrorCode, AttemptCount);

    public void BeginAttempt(DateTimeOffset now)
    {
        if (State != PaymentOperationState.NotStarted)
            throw new InvalidOperationException($"Cannot begin Payment attempt from {State}.");
        if (OperationType == PaymentOperationType.Void) return;
        Transition(OperationType switch
        {
            PaymentOperationType.Authorize => PaymentOperationState.Authorizing,
            PaymentOperationType.Capture => PaymentOperationState.Capturing,
            PaymentOperationType.Void => throw new InvalidOperationException(),
            _ => throw new ArgumentOutOfRangeException()
        }, now);
    }

    public PaymentCommandResult CurrentResult() => Result(PaymentCommandDisposition.ExistingResult);

    public PaymentCommandResult Execute(PaymentProviderMode mode, DateTimeOffset now, TimeSpan? delay = null)
    {
        if (now < UpdatedAt) now = UpdatedAt;
        if (!Enum.IsDefined(mode))
            throw new ArgumentOutOfRangeException(nameof(mode));
        if (State is not (PaymentOperationState.NotStarted or PaymentOperationState.Authorizing or
            PaymentOperationState.Capturing or PaymentOperationState.CapturePending))
            return Result(PaymentCommandDisposition.ExistingResult);

        if (State == PaymentOperationState.NotStarted && OperationType != PaymentOperationType.Void)
            throw new InvalidOperationException("BeginAttempt is required before executing a provider operation.");

        AttemptCount++;
        if (mode is PaymentProviderMode.TimeoutBeforeEffect or PaymentProviderMode.Transient503)
        {
            if (OperationType == PaymentOperationType.Capture)
                Transition(AttemptCount >= MaxCaptureAttempts
                    ? PaymentOperationState.RequiresReview : PaymentOperationState.CapturePending, now);
            else if (OperationType == PaymentOperationType.Authorize && AttemptCount >= MaxAuthorizeAttempts)
                Transition(PaymentOperationState.RequiresReview, now);
            ProviderErrorCode = mode == PaymentProviderMode.TimeoutBeforeEffect
                ? "PROVIDER_OUTCOME_UNKNOWN" : "PROVIDER_TRANSIENT_FAILURE";
            UpdatedAt = now;
            return Result(PaymentCommandDisposition.Pending);
        }
        if (mode == PaymentProviderMode.SlowSuccess && delay.GetValueOrDefault() > TimeSpan.Zero)
            Thread.Sleep(delay!.Value);

        if (mode == PaymentProviderMode.Decline)
        {
            Transition(OperationType switch
            {
                PaymentOperationType.Authorize => PaymentOperationState.AuthFailed,
                PaymentOperationType.Capture => AttemptCount >= MaxCaptureAttempts
                    ? PaymentOperationState.RequiresReview : PaymentOperationState.CapturePending,
                PaymentOperationType.Void => PaymentOperationState.RequiresReview,
                _ => throw new ArgumentOutOfRangeException()
            }, now);
            ProviderErrorCode = "PROVIDER_DECLINED";
            return Result(OperationType == PaymentOperationType.Authorize
                ? PaymentCommandDisposition.Applied
                : PaymentCommandDisposition.Pending);
        }

        // Deterministic provider boundary: the same operation key resolves to
        // the same simulated effect identity, including after process restart.
        var effectBytes = SHA256.HashData(Encoding.UTF8.GetBytes($"provider-effect|{OperationKey}"));
        var effectId = new Guid(effectBytes.AsSpan(0, 16));
        Transition(OperationType switch
        {
            PaymentOperationType.Authorize => PaymentOperationState.Authorized,
            PaymentOperationType.Capture => PaymentOperationState.Captured,
            PaymentOperationType.Void => PaymentOperationState.Voided,
            _ => throw new ArgumentOutOfRangeException()
        }, now);

        ProviderEffectId = effectId;
        ProviderErrorCode = null;

        if (mode == PaymentProviderMode.TimeoutAfterEffect)
            return Result(PaymentCommandDisposition.Pending, "PROVIDER_RESPONSE_LOST");

        return Result(PaymentCommandDisposition.Applied);
    }

    private void Transition(PaymentOperationState next, DateTimeOffset now)
    {
        var allowed = (State, next) switch
        {
            (PaymentOperationState.NotStarted, PaymentOperationState.Authorizing or PaymentOperationState.Capturing) => true,
            (PaymentOperationState.NotStarted, PaymentOperationState.Voided or PaymentOperationState.RequiresReview) => true,
            (PaymentOperationState.Authorizing, PaymentOperationState.Authorized or PaymentOperationState.AuthFailed or PaymentOperationState.RequiresReview) => true,
            (PaymentOperationState.Capturing, PaymentOperationState.Captured or PaymentOperationState.CapturePending or PaymentOperationState.RequiresReview) => true,
            (PaymentOperationState.CapturePending, PaymentOperationState.Captured or PaymentOperationState.RequiresReview or PaymentOperationState.CapturePending) => true,
            _ => false
        };
        if (!allowed)
            throw new InvalidOperationException($"Illegal payment transition {State} -> {next}.");
        State = next;
        UpdatedAt = now;
    }

    private PaymentCommandResult Result(PaymentCommandDisposition disposition, string? errorCode = null) =>
        new(disposition, State, Id, ProviderEffectOccurred, ProviderEffectId, errorCode ?? ProviderErrorCode);

    private static string Fingerprint(Guid tripId, PaymentOperationType type, long amountMinor, string currency, string? authorizationOperationKey)
    {
        var bytes = Encoding.UTF8.GetBytes($"{tripId:D}|{type}|{amountMinor}|{currency.ToUpperInvariant()}|{authorizationOperationKey}");
        return Convert.ToHexString(SHA256.HashData(bytes));
    }
}
