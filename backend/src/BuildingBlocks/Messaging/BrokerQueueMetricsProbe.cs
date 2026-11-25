using RabbitMQ.Client;

namespace RideHailing.Messaging;

/// <summary>
/// Samples declared queue depth on a dedicated channel and publishes the
/// latest observation through the shared OTel gauge. Sampling failures never
/// stop the business consumer: the next interval retries. This is a bounded,
/// course-scale broker metric, not a replacement for RabbitMQ management
/// alerting.
/// </summary>
public sealed class BrokerQueueMetricsProbe : IAsyncDisposable
{
    private readonly IChannel channel;
    private readonly IReadOnlyList<string> queues;

    private BrokerQueueMetricsProbe(IChannel channel, IReadOnlyList<string> queues)
    {
        this.channel = channel;
        this.queues = queues;
    }

    public static async Task<BrokerQueueMetricsProbe> CreateAsync(
        IConnection connection, IEnumerable<string>? queues = null, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(connection);
        var names = (queues ?? RabbitTopologyV1.AllQueueNames).Distinct(StringComparer.Ordinal).ToArray();
        if (names.Length == 0) throw new ArgumentException("At least one queue is required.", nameof(queues));
        var channel = await connection.CreateChannelAsync(cancellationToken: cancellationToken);
        return new(channel, names);
    }

    public IReadOnlyList<string> Queues => queues;

    public async Task SampleAsync(CancellationToken cancellationToken = default)
    {
        foreach (var queue in queues)
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                var depth = await channel.MessageCountAsync(queue, cancellationToken);
                MessagingMetrics.ObserveQueueDepth(queue, depth);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                // Queue depth is diagnostic only. A closed channel or a
                // temporarily absent queue must not become business failure.
            }
        }
    }

    public async Task RunAsync(TimeSpan interval, CancellationToken cancellationToken = default)
    {
        if (interval < TimeSpan.FromMilliseconds(250) || interval > TimeSpan.FromMinutes(1))
            throw new ArgumentOutOfRangeException(nameof(interval));
        using var timer = new PeriodicTimer(interval);
        do
        {
            await SampleAsync(cancellationToken);
        }
        while (await timer.WaitForNextTickAsync(cancellationToken));
    }

    public async ValueTask DisposeAsync() => await channel.DisposeAsync();
}
