using Payment.Contracts;
using Payment.Domain;
using Payment.Persistence;

namespace Payment.Tests;

public sealed class PaymentContractTests
{
    [Theory]
    [InlineData(PaymentOperationType.Authorize)]
    [InlineData(PaymentOperationType.Capture)]
    [InlineData(PaymentOperationType.Void)]
    public void Duplicate_does_not_retry_pending_or_change_terminal_result(PaymentOperationType type)
    {
        var ledger = new PaymentDatabase();
        var trip = Guid.NewGuid();
        if (type != PaymentOperationType.Authorize)
            ledger.Execute("auth", trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        var authorization = type == PaymentOperationType.Authorize ? null : "auth";
        var first = ledger.Execute("effect", trip, type, 1000, "USD", PaymentProviderMode.TimeoutBeforeEffect,
            DateTimeOffset.UtcNow, authorizationOperationKey: authorization);
        var replay = ledger.Execute("effect", trip, type, 1000, "USD", PaymentProviderMode.Success,
            DateTimeOffset.UtcNow, authorizationOperationKey: authorization);
        Assert.Equal(first.State, replay.State);
        Assert.Equal(first.OperationId, replay.OperationId);
        Assert.False(replay.ProviderEffectOccurred);
        var operation = ledger.Snapshot().Single(x => x.OperationKey == "effect");
        var receipt = PaymentReceiptV1.From(operation);
        Assert.Equal("Checking payment status", receipt.ResultLabel);
        Assert.DoesNotContain("FAILED", receipt.PaymentStatus);
    }

    [Theory]
    [InlineData(PaymentOperationType.Authorize, "PaymentAuthorized")]
    [InlineData(PaymentOperationType.Capture, "PaymentCaptured")]
    [InlineData(PaymentOperationType.Void, "PaymentVoided")]
    public void Event_identity_is_stable_and_receipt_omits_provider_details(PaymentOperationType type, string name)
    {
        var op = PaymentOperation.Create("key", Guid.NewGuid(), type, 1000, "USD", DateTimeOffset.UtcNow);
        op.BeginAttempt(DateTimeOffset.UtcNow);
        op.Execute(PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        var first = PaymentEventV1.From(op)!;
        Assert.Equal(name, first.MessageType);
        Assert.Equal(first, PaymentEventV1.From(op.CopyForUpdate()));
        var json = System.Text.Json.JsonSerializer.Serialize(PaymentReceiptV1.From(op));
        Assert.DoesNotContain("Provider", json);
        Assert.DoesNotContain(op.OperationKey, json);
    }
}
