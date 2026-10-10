using Payment.Domain;
using Payment.Persistence;

namespace Payment.Tests;

public sealed class PaymentOperationTests
{
    private static readonly DateTimeOffset Now = new(2026, 10, 3, 12, 0, 0, TimeSpan.Zero);

    [Theory]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.Success, PaymentOperationState.Authorized)]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.Decline, PaymentOperationState.AuthFailed)]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.TimeoutBeforeEffect, PaymentOperationState.Authorizing)]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.TimeoutAfterEffect, PaymentOperationState.Authorized)]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.Transient503, PaymentOperationState.Authorizing)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.Success, PaymentOperationState.Captured)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.TimeoutBeforeEffect, PaymentOperationState.CapturePending)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.Transient503, PaymentOperationState.CapturePending)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.TimeoutAfterEffect, PaymentOperationState.Captured)]
    public void Provider_modes_have_deterministic_state_and_effect(
        PaymentOperationType type, PaymentProviderMode mode, PaymentOperationState expected)
    {
        var operation = Create(type, $"{Guid.NewGuid():N}-{mode}");
        operation.BeginAttempt(Now);
        var result = operation.Execute(mode, Now.AddSeconds(1));

        Assert.Equal(expected, result.State);
        Assert.Equal(mode is PaymentProviderMode.Success or PaymentProviderMode.TimeoutAfterEffect,
            result.ProviderEffectOccurred);
        Assert.Equal(result.ProviderEffectOccurred, result.ProviderEffectId.HasValue);
    }

    [Fact]
    public void Timeout_after_effect_can_be_reconciled_by_same_operation()
    {
        var key = Guid.NewGuid().ToString("N");
        var tripId = Guid.NewGuid();
        var first = PaymentOperation.Create(key, tripId, PaymentOperationType.Authorize,
            2599, "USD", Now);
        first.BeginAttempt(Now);
        var firstResult = first.Execute(PaymentProviderMode.TimeoutAfterEffect, Now);
        var recovered = PaymentOperation.Rehydrate(first.Id, first.OperationKey, first.TripId,
            first.OperationType, first.AmountMinor, first.Currency, first.State,
            first.ProviderEffectId, first.CreatedAt, first.UpdatedAt);
        var retry = recovered.Execute(PaymentProviderMode.Success, Now.AddSeconds(1));

        Assert.Equal(PaymentOperationState.Authorized, retry.State);
        Assert.Equal(firstResult.ProviderEffectId, retry.ProviderEffectId);
    }

    [Theory]
    [InlineData(PaymentOperationType.Void, PaymentOperationState.RequiresReview)]
    [InlineData(PaymentOperationType.Authorize, PaymentOperationState.AuthFailed)]
    public void Rehydrated_terminal_operation_cannot_execute_illegal_transition(
        PaymentOperationType type, PaymentOperationState state)
    {
        var operation = PaymentOperation.Rehydrate(Guid.NewGuid(), Guid.NewGuid().ToString("N"),
            Guid.NewGuid(), type, 1000, "USD", state, null, Now, Now);

        var result = operation.Execute(PaymentProviderMode.Success, Now.AddSeconds(1));

        Assert.Equal(PaymentCommandDisposition.ExistingResult, result.Disposition);
        Assert.Equal(state, result.State);
    }

    [Fact]
    public void Capture_or_void_cannot_begin_without_authorization_is_enforced_by_payment_boundary()
    {
        var database = new PaymentDatabase();
        var result = database.Execute("capture-1", Guid.NewGuid(), PaymentOperationType.Capture,
            1000, "USD", PaymentProviderMode.Success, Now, authorizationOperationKey: "missing-auth");

        Assert.Equal(PaymentCommandDisposition.Conflict, result.Disposition);
        Assert.Equal("PAYMENT_NOT_AUTHORIZED", result.ErrorCode);
        Assert.Empty(database.Snapshot());
    }

    [Fact]
    public void Capture_uses_current_trip_authorization_identity()
    {
        var database = new PaymentDatabase();
        var tripId = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;
        var authorization = database.Execute("auth-current", tripId, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, now);
        var capture = database.Execute("capture-current", tripId, PaymentOperationType.Capture,
            1000, "USD", PaymentProviderMode.Success, now.AddSeconds(1),
            authorizationOperationKey: "auth-current");

        Assert.Equal(PaymentOperationState.Authorized, authorization.State);
        Assert.Equal(PaymentOperationState.Captured, capture.State);
    }

    [Fact]
    public void Void_after_capture_is_rejected_without_creating_a_second_terminal_effect()
    {
        var database = new PaymentDatabase();
        var tripId = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;
        database.Execute("auth-before-capture", tripId, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, now);
        database.Execute("capture-terminal", tripId, PaymentOperationType.Capture,
            1000, "USD", PaymentProviderMode.Success, now.AddSeconds(1),
            authorizationOperationKey: "auth-before-capture");

        var rejected = database.Execute("void-after-capture", tripId, PaymentOperationType.Void,
            1000, "USD", PaymentProviderMode.Success, now.AddSeconds(2),
            authorizationOperationKey: "auth-before-capture");

        Assert.Equal(PaymentCommandDisposition.Conflict, rejected.Disposition);
        Assert.Equal("PAYMENT_TERMINAL_OPERATION_EXISTS", rejected.ErrorCode);
        Assert.Equal(2, database.Snapshot().Count);
    }

    [Theory]
    [InlineData(PaymentOperationType.Capture)]
    [InlineData(PaymentOperationType.Void)]
    public void Followup_requires_matching_authorized_amount_and_currency(PaymentOperationType type)
    {
        var database = new PaymentDatabase();
        var trip = Guid.NewGuid();
        database.Execute("auth", trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, Now);
        Assert.Equal(PaymentCommandDisposition.Conflict, database.Execute("followup", trip, type,
            999, "USD", PaymentProviderMode.Success, Now, authorizationOperationKey: "auth").Disposition);
        Assert.Equal(PaymentCommandDisposition.Conflict, database.Execute("followup", trip, type,
            1000, "EUR", PaymentProviderMode.Success, Now, authorizationOperationKey: "auth").Disposition);
        Assert.Single(database.Snapshot());
    }

    [Fact]
    public void Reusing_key_with_different_authorization_is_a_conflict()
    {
        var database = new PaymentDatabase();
        var trip = Guid.NewGuid();
        database.Execute("auth", trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, Now);
        database.Execute("capture", trip, PaymentOperationType.Capture, 1000, "USD", PaymentProviderMode.Success, Now,
            authorizationOperationKey: "auth");
        var conflict = database.Execute("capture", trip, PaymentOperationType.Capture, 1000, "USD", PaymentProviderMode.Success, Now,
            authorizationOperationKey: "other");
        Assert.Equal("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST", conflict.ErrorCode);
        Assert.Equal(PaymentCommandDisposition.Conflict, database.Execute("new-auth", trip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, Now).Disposition);
    }

    [Fact]
    public void Execute_without_begin_does_not_mutate_provider_effect()
    {
        var operation = Create(PaymentOperationType.Capture, "capture");
        Assert.Throws<InvalidOperationException>(() => operation.Execute(PaymentProviderMode.Success, Now));
        Assert.False(operation.ProviderEffectOccurred);
        Assert.Equal(PaymentOperationState.NotStarted, operation.State);
    }

    [Theory]
    [InlineData(PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentProviderMode.Transient503)]
    public void Pending_capture_can_recover_with_the_same_identity(PaymentProviderMode mode)
    {
        var operation = Create(PaymentOperationType.Capture, "capture-pending");
        operation.BeginAttempt(Now);
        var pending = operation.Execute(mode, Now.AddSeconds(1));
        Assert.Equal(PaymentOperationState.CapturePending, pending.State);
        Assert.NotNull(pending.ErrorCode);
        var recovered = operation.CopyForUpdate();
        Assert.Equal(pending.ErrorCode, recovered.ProviderErrorCode);
        var result = recovered.Execute(PaymentProviderMode.Success, Now.AddSeconds(2));
        Assert.Equal(PaymentOperationState.Captured, result.State);
        Assert.Equal(pending.OperationId, result.OperationId);
        Assert.Null(result.ErrorCode);
    }

    [Fact]
    public void Terminal_decline_replay_keeps_canonical_failure_code()
    {
        var operation = Create(PaymentOperationType.Authorize, "declined");
        operation.BeginAttempt(Now);
        var first = operation.Execute(PaymentProviderMode.Decline, Now);
        var replay = operation.CopyForUpdate().Execute(PaymentProviderMode.Success, Now.AddSeconds(1));
        Assert.Equal("PROVIDER_DECLINED", first.ErrorCode);
        Assert.Equal(first.ErrorCode, replay.ErrorCode);
        Assert.Equal(first.State, replay.State);
        Assert.False(replay.ProviderEffectOccurred);
    }

    private static PaymentOperation Create(PaymentOperationType type, string key) =>
        PaymentOperation.Create(key, Guid.NewGuid(), type, 2599, "USD", Now);
}
