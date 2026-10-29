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
    public static readonly Meter Meter = new("RideHailing.Messaging", "1.0.0");
    public static readonly Counter<long> Duplicate = Meter.CreateCounter<long>("consumer_duplicate_total");
    public static readonly Counter<long> Redelivery = Meter.CreateCounter<long>("consumer_redelivery_total");
    public static readonly Counter<long> ProcessFailed = Meter.CreateCounter<long>("consumer_process_fail_total");
    public static readonly Counter<long> Acknowledged = Meter.CreateCounter<long>("consumer_ack_total");
    public static readonly Counter<long> Retry = Meter.CreateCounter<long>("messaging_retry_total");
    public static readonly Counter<long> DeadLetter = Meter.CreateCounter<long>("messaging_dlq_total");
}
