using System.Collections.Concurrent;

namespace RideHailing.Messaging;

/// <summary>Explicitly injected test/demo barriers. No HTTP or configuration switch can arm a point.</summary>
public sealed class FaultPointProvider
{
    public const string AfterCommitBeforeAck = "Consumer.AfterBusinessCommitBeforeAck";
    public const string AfterConfirmBeforeMark = "Outbox.AfterConfirmBeforeMarkSent";
    // Canonical A-W11 Trip/Saga/Outbox windows (docs/05A §15.3, docs/03 §15.2).
    public const string TripAfterBusinessCommitBeforeResponse = "Trip.AfterBusinessCommitBeforeResponse";
    public const string OutboxAfterPublishBeforeMark = "Outbox.AfterPublishBeforeMark";
    public const string SagaAfterPersistBeforeDispatch = "Saga.AfterPersistBeforeDispatch";
    public const string AfterPaymentEffect = "Payment.AfterEffectBeforeResponse";
    public const string BeforePublish = "Publisher.BeforePublish";
    public const string BeforeNotificationSend = "Notification.BeforeSend";
    private readonly ConcurrentDictionary<string, Barrier> points = new(StringComparer.Ordinal);
    private readonly bool enabled;

    public FaultPointProvider(string environment, bool enabled = false)
    {
        if (enabled && environment is not ("Testing" or "Demo"))
            throw new InvalidOperationException("Fault points require Testing or Demo.");
        this.enabled = enabled;
    }

    public Barrier Arm(string name, TimeSpan timeout)
    {
        if (!enabled) throw new InvalidOperationException("Fault points are disabled.");
        if (string.IsNullOrWhiteSpace(name) || timeout <= TimeSpan.Zero || timeout > TimeSpan.FromMinutes(2))
            throw new ArgumentOutOfRangeException(nameof(timeout));
        var barrier = new Barrier(timeout);
        if (!points.TryAdd(name, barrier)) throw new InvalidOperationException("Point already armed.");
        return barrier;
    }

    public async Task HitAsync(string name, CancellationToken ct)
    {
        if (!enabled || !points.TryRemove(name, out var barrier)) return;
        barrier.Entered.TrySetResult();
        await barrier.Release.Task.WaitAsync(barrier.Timeout, ct);
    }

    public sealed class Barrier(TimeSpan timeout)
    {
        internal TimeSpan Timeout { get; } = timeout;
        internal TaskCompletionSource Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource Release { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public Task Reached => Entered.Task;
        public void Continue() => Release.TrySetResult();
        public void Fail() => Release.TrySetException(new IOException("Injected test transport failure."));
    }
}
