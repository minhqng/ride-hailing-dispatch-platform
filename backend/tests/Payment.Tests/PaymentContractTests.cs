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
    public static IEnumerable<object[]> ReplayCases() =>
        from type in Enum.GetValues<PaymentOperationType>()
        from mode in Enum.GetValues<PaymentProviderMode>()
        select new object[] { type, mode };

    [Theory]
    [MemberData(nameof(ReplayCases))]
    public void Replay_preserves_every_canonical_result_and_timestamp(PaymentOperationType type, PaymentProviderMode mode)
    {
        var ledger = new PaymentDatabase();
        var trip = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;
        if (type != PaymentOperationType.Authorize)
            ledger.Execute("auth", trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, now);
        var authorization = type == PaymentOperationType.Authorize ? null : "auth";
        ledger.Execute("key", trip, type, 1000, "USD", mode, now, authorizationOperationKey: authorization);
        var saved = ledger.Snapshot().Single(x => x.OperationKey == "key");
        var replay = ledger.Execute("key", trip, type, 1000, "usd", PaymentProviderMode.Success,
            now.AddMinutes(1), authorizationOperationKey: authorization);
        Assert.Equal(saved.CurrentResult(), replay);
        Assert.Equal(saved.UpdatedAt, ledger.Snapshot().Single(x => x.OperationKey == "key").UpdatedAt);
        Assert.Equal(PaymentEventV1.From(saved), PaymentEventV1.From(ledger.Snapshot().Single(x => x.OperationKey == "key")));
    }

    [Theory]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.Success, "PaymentAuthorized", "AUTHORIZED")]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.Decline, "PaymentAuthorizationFailed", "AUTH_FAILED")]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.Success, "PaymentCaptured", "CAPTURED")]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.TimeoutBeforeEffect, "PaymentCapturePending", "CAPTURE_PENDING")]
    [InlineData(PaymentOperationType.Void, PaymentProviderMode.Decline, "PaymentRequiresReview", "REQUIRES_REVIEW")]
    [InlineData(PaymentOperationType.Void, PaymentProviderMode.Success, "PaymentVoided", "VOIDED")]
    public void All_six_wire_events_have_stable_identity_and_safe_receipt(
        PaymentOperationType type, PaymentProviderMode mode, string name, string status)
    {
        var op = PaymentOperation.Create("stable-key", Guid.NewGuid(), type, 1000, "USD", DateTimeOffset.UtcNow);
        op.BeginAttempt(op.CreatedAt);
        op.Execute(mode, op.CreatedAt);
        var message = PaymentEventV1.From(op)!;
        Assert.Equal(name, message.MessageType);
        Assert.Equal(1, message.SchemaVersion);
        Assert.Equal(op.Id, message.OperationId);
        Assert.Equal(op.TripId, message.TripId);
        Assert.Equal(op.OperationKey, message.OperationKey);
        Assert.Equal(op.UpdatedAt, message.OccurredAt);
        Assert.Equal(status, message.PaymentStatus);
        Assert.Equal(status, PaymentReceiptV1.From(op).PaymentStatus);
        Assert.Equal(message, PaymentEventV1.From(op.CopyForUpdate()));
    }

}
