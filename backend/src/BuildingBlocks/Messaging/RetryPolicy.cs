using System.Collections.Concurrent;
using System.Diagnostics.Metrics;

namespace RideHailing.Messaging;

public enum FailureClass { TransientDependency, PermanentSchema, DomainConflict, Duplicate, UnknownSideEffect, AuthOrConfiguration }
public enum FailureAction { Retry, DeadLetter, Reject, Reconcile, Acknowledge }

public sealed record RetryPolicy(int MaxAttempts = 3, int DelayMilliseconds = 5000, ushort Prefetch = 4)
{
    public static RetryPolicy Default { get; } = new();
    public void Validate()
    {
        if (MaxAttempts is < 1 or > 10 || DelayMilliseconds is < 1 or > 300000 || Prefetch is < 1 or > 100)
            throw new ArgumentOutOfRangeException(nameof(RetryPolicy));
    }
    public FailureAction Decide(FailureClass failure, int attempt)
    {
        Validate();
        if (attempt < 1 || attempt > MaxAttempts) return FailureAction.DeadLetter;
        return failure switch
        {
            FailureClass.Duplicate => FailureAction.Acknowledge,
            FailureClass.DomainConflict => FailureAction.Reject,
            FailureClass.UnknownSideEffect => FailureAction.Reconcile,
            FailureClass.TransientDependency when attempt < MaxAttempts => FailureAction.Retry,
            _ => FailureAction.DeadLetter
        };
    }
}

public sealed record FailureMetadata(string MessageId, string MessageType, int SchemaVersion,
    string CorrelationId, int Attempt, FailureClass FailureClass, DateTimeOffset FirstFailure,
    DateTimeOffset LastFailure, string? Reason = null);

public static class MessagingMetrics
{
    private static readonly ConcurrentDictionary<string, long> QueueDepths = new(StringComparer.Ordinal);

    public static readonly Meter Meter = new("RideHailing.Messaging", "1.0.0");
    public static readonly Counter<long> Duplicate = Meter.CreateCounter<long>("consumer_duplicate_total");
    public static readonly Counter<long> Redelivery = Meter.CreateCounter<long>("consumer_redelivery_total");
    public static readonly Counter<long> ProcessFailed = Meter.CreateCounter<long>("consumer_process_fail_total");
    public static readonly Counter<long> Acknowledged = Meter.CreateCounter<long>("consumer_ack_total");
    public static readonly Counter<long> Retry = Meter.CreateCounter<long>("messaging_retry_total");
    public static readonly Counter<long> DeadLetter = Meter.CreateCounter<long>("messaging_dlq_total");
    public static readonly Counter<long> Publishes = Meter.CreateCounter<long>("messaging_publish_total");
    public static readonly Histogram<double> PublishDuration = Meter.CreateHistogram<double>("messaging_publish_duration_ms");
    public static readonly Histogram<double> ConsumerLatency = Meter.CreateHistogram<double>("consumer_latency_ms");
    public static readonly Counter<long> ConsumerDeliveries = Meter.CreateCounter<long>("consumer_delivery_total");
    public static readonly ObservableGauge<long> QueueDepth = Meter.CreateObservableGauge(
        "broker_queue_depth", ObserveQueueDepths);

    public static void RecordPublish(string destination, PublishOutcome outcome, TimeSpan elapsed)
    {
        var tags = new[]
        {
            new KeyValuePair<string, object?>("messaging.destination.name", destination),
            new KeyValuePair<string, object?>("messaging.publish.outcome", outcome.ToString())
        };
        Publishes.Add(1, tags);
        PublishDuration.Record(elapsed.TotalMilliseconds, tags);
    }

    public static void RecordConsumerDelivery(string queue, bool redelivered)
    {
        ConsumerDeliveries.Add(1,
            new KeyValuePair<string, object?>("messaging.destination.name", queue),
            new KeyValuePair<string, object?>("messaging.redelivered", redelivered));
        if (redelivered) Redelivery.Add(1, new KeyValuePair<string, object?>("messaging.destination.name", queue));
    }

    public static void RecordConsumerLatency(string queue, string outcome, TimeSpan elapsed) =>
        ConsumerLatency.Record(elapsed.TotalMilliseconds,
            new KeyValuePair<string, object?>("messaging.destination.name", queue),
            new KeyValuePair<string, object?>("messaging.consumer.outcome", outcome));

    public static void ObserveQueueDepth(string queue, long depth)
    {
        if (string.IsNullOrWhiteSpace(queue)) throw new ArgumentException("Queue is required.", nameof(queue));
        QueueDepths[queue] = Math.Max(0, depth);
    }

    /// <summary>Test/collector boundary for a deterministic queue-depth snapshot.</summary>
    public static void ClearQueueDepth() => QueueDepths.Clear();

    private static IEnumerable<Measurement<long>> ObserveQueueDepths() =>
        QueueDepths.Select(pair => new Measurement<long>(pair.Value,
            new KeyValuePair<string, object?>("messaging.destination.name", pair.Key))).ToArray();
}
