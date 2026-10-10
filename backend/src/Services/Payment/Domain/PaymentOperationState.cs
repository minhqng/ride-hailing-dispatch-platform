namespace Payment.Domain;

public enum PaymentOperationState
{
    NotStarted,
    Authorizing,
    Authorized,
    AuthFailed,
    Voided,
    Capturing,
    Captured,
    CapturePending,
    RequiresReview
}

public enum PaymentOperationType
{
    Authorize,
    Capture,
    Void
}

public enum PaymentProviderMode
{
    Success,
    Decline,
    Transient503,
    TimeoutBeforeEffect,
    TimeoutAfterEffect,
    SlowSuccess
}

public enum PaymentCommandDisposition
{
    Applied,
    ExistingResult,
    Pending,
    Conflict
}

public sealed record PaymentCommandResult(
    PaymentCommandDisposition Disposition,
    PaymentOperationState State,
    Guid OperationId,
    bool ProviderEffectOccurred,
    Guid? ProviderEffectId,
    string? ErrorCode = null);
