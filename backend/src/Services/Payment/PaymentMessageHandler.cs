using Payment.Domain;
using Payment.Persistence;
using RideHailing.Messaging;
using Npgsql;

namespace Payment;

public sealed record PaymentMessage(Guid TripId, string OperationKey, long AmountMinor, string Currency,
    string? AuthorizationOperationKey = null);

public sealed class PaymentMessageHandler(PaymentRepository repository)
{
    public async Task HandleAsync(MessageEnvelopeV1<PaymentMessage> envelope, CancellationToken cancellationToken)
    {
        var type = envelope.MessageType switch {
            "AuthorizePayment" => PaymentOperationType.Authorize, "CapturePayment" => PaymentOperationType.Capture,
            "VoidPayment" => PaymentOperationType.Void, _ => throw new MessageHandlingException(FailureClass.PermanentSchema) };
        try
        {
            envelope.Validate();
            var request = envelope.Payload;
            if (envelope.AggregateId != request.TripId.ToString("D"))
                throw new MessageHandlingException(FailureClass.PermanentSchema);
            // Validate poison input before opening a dependency connection.
            _ = PaymentOperation.Create(request.OperationKey, request.TripId, type,
                request.AmountMinor, request.Currency, DateTimeOffset.UtcNow, request.AuthorizationOperationKey);
            var result = await repository.ExecuteAsync(request.OperationKey, request.TripId, type,
                request.AmountMinor, request.Currency, PaymentProviderMode.Success, DateTimeOffset.UtcNow,
                authorizationOperationKey: request.AuthorizationOperationKey, cancellationToken: cancellationToken);
            if (result.Disposition == PaymentCommandDisposition.Conflict)
                throw new MessageHandlingException(FailureClass.DomainConflict);
        }
        catch (ArgumentException) { throw new MessageHandlingException(FailureClass.PermanentSchema); }
        catch (NpgsqlException error)
        {
            throw new MessageHandlingException(error.IsTransient
                ? FailureClass.TransientDependency : FailureClass.AuthOrConfiguration);
        }
    }
}
