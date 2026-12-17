using System.Security.Cryptography;
using System.Text;
using Payment.Domain;

namespace Payment.Contracts;

// Wire contract shared with Trip and Notification. The operation key is created and durably recorded
// by Trip/Saga before dispatch. Transport retries never generate a new key.
public sealed record PaymentEventV1(Guid MessageId, string MessageType, int SchemaVersion,
    Guid TripId, Guid OperationId, string OperationKey, string PaymentStatus,
    long AmountMinor, string Currency, DateTimeOffset OccurredAt)
{
    public static PaymentEventV1? From(PaymentOperation operation)
    {
        var name = operation.State switch
        {
            PaymentOperationState.Authorized => "PaymentAuthorized",
            PaymentOperationState.AuthFailed => "PaymentAuthorizationFailed",
            PaymentOperationState.Captured => "PaymentCaptured",
            PaymentOperationState.CapturePending => "PaymentCapturePending",
            PaymentOperationState.RequiresReview => "PaymentRequiresReview",
            PaymentOperationState.Voided => "PaymentVoided",
            _ => null
        };
        if (name is null) return null;
        var identity = SHA256.HashData(Encoding.UTF8.GetBytes($"{operation.Id:D}|{name}|1"));
        return new(new Guid(identity.AsSpan(0, 16)), name, 1, operation.TripId, operation.Id,
            operation.OperationKey, PaymentReceiptV1.StatusFor(operation.State),
            operation.AmountMinor, operation.Currency, operation.UpdatedAt);
    }
}

public sealed record PaymentReceiptV1(Guid TripId, string PaymentStatus, long AmountMinor,
    string Currency, string ResultLabel)
{
    public static PaymentReceiptV1 From(PaymentOperation operation)
    {
        var status = StatusFor(operation.State);
        return new(operation.TripId, status, operation.AmountMinor, operation.Currency, status switch
        {
            "AUTHORIZED" => "Payment authorized", "CAPTURED" => "Payment completed",
            "AUTH_FAILED" => "Authorization declined", "VOIDED" => "Authorization voided",
            "REQUIRES_REVIEW" => "Payment needs review", _ => "Checking payment status"
        });
    }

    public static string StatusFor(PaymentOperationState state) => state switch
    {
        PaymentOperationState.NotStarted => "NOT_STARTED", PaymentOperationState.Authorizing => "PENDING",
        PaymentOperationState.Authorized => "AUTHORIZED", PaymentOperationState.AuthFailed => "AUTH_FAILED",
        PaymentOperationState.Capturing or PaymentOperationState.CapturePending => "CAPTURE_PENDING",
        PaymentOperationState.Captured => "CAPTURED", PaymentOperationState.Voided => "VOIDED",
        PaymentOperationState.RequiresReview => "REQUIRES_REVIEW",
        _ => throw new ArgumentOutOfRangeException(nameof(state))
    };
}
