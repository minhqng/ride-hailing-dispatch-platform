using RabbitMQ.Client;
using RideHailing.Messaging;

namespace Notification;

public sealed class NotificationMessageWorker(IConfiguration configuration, NotificationPipeline pipeline,
    INotificationSender sender, ILogger<NotificationMessageWorker> logger) : BackgroundService
{
    // Episodic reconnect budget (mirrors PaymentMessageWorker): only CONSECUTIVE
    // transport failures count. A successful (re)connect resets the episode, so
    // spaced broker restarts never exhaust a process-lifetime counter. A
    // sustained outage faults observably after the third consecutive failure.
    private const int MaxConsecutiveFailures = 3;
    private static readonly TimeSpan ReconnectDelay = TimeSpan.FromSeconds(10);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var budget = new ReconnectBudget(MaxConsecutiveFailures);
        for (;;)
        {
            try
            {
                var factory = new ConnectionFactory {
                    HostName = configuration["Messaging:Host"] ?? "rabbitmq", Port = configuration.GetValue("Messaging:Port", 5672),
                    UserName = configuration["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
                    Password = configuration["Messaging:Password"] ?? throw new InvalidOperationException("Broker password required."),
                    AutomaticRecoveryEnabled = false
                };
                await using var connection = await factory.CreateConnectionAsync(ct);
                await using (var channel = await connection.CreateChannelAsync(cancellationToken: ct)) await RabbitTopologyV1.DeclareAsync(channel, ct);
                // A new episode starts only after the connection AND topology
                // are healthy; a persistent declare failure therefore still
                // counts toward the bounded consecutive-failure budget.
                budget.RecordSuccess();
                using var run = CancellationTokenSource.CreateLinkedTokenSource(ct);
                await using var brokerMetrics = await BrokerQueueMetricsProbe.CreateAsync(
                    connection, RabbitTopologyV1.QueueFamily("notification.commands.v1"), run.Token);
                var brokerSampling = brokerMetrics.RunAsync(TimeSpan.FromSeconds(5), run.Token);
                var consumer = ManualAckConsumer.RunAsync<NotificationSignal>(connection, "notification.commands.v1", pipeline.EnqueueAsync, run.Token);
                var delivery = DeliverAsync(run.Token);
                try { await await Task.WhenAny(consumer, delivery, brokerSampling); }
                finally { await run.CancelAsync(); try { await Task.WhenAll(consumer, delivery, brokerSampling); } catch { } }
                throw new IOException("Notification worker stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { return; }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                var decision = budget.RecordFailure();
                if (decision.IsTerminal)
                {
                    logger.LogCritical(ex,
                        "Notification message transport unrecoverable after {Count} consecutive failures; worker faulted.",
                        decision.ConsecutiveFailures);
                    throw;
                }
                logger.LogWarning(ex, "Notification transport reconnect attempt {Attempt}.", decision.ConsecutiveFailures);
                await Task.Delay(ReconnectDelay, ct);
            }
        }
    }
    private async Task DeliverAsync(CancellationToken ct) {
        while (!ct.IsCancellationRequested) {
            if (!await pipeline.DeliverOneAsync(sender, ct)) await Task.Delay(TimeSpan.FromSeconds(1), ct);
        }
    }
}

/// <summary>
/// Consecutive-failure budget for transport reconnects. A success resets the
/// episode; only an uninterrupted failure streak reaches the terminal fault.
/// </summary>
public sealed class ReconnectBudget(int maxConsecutiveFailures)
{
    public int ConsecutiveFailures { get; private set; }

    public void RecordSuccess() => ConsecutiveFailures = 0;

    public ReconnectDecision RecordFailure()
    {
        ConsecutiveFailures++;
        return new ReconnectDecision(ConsecutiveFailures, ConsecutiveFailures >= maxConsecutiveFailures);
    }
}

public sealed record ReconnectDecision(int ConsecutiveFailures, bool IsTerminal);
