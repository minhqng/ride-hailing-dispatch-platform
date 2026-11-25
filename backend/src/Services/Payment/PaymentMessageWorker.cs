using RideHailing.Messaging;

namespace Payment;

public sealed class PaymentMessageWorker(IConfiguration configuration, IHostEnvironment environment,
    PaymentMessageHandler handler, Payment.Persistence.PaymentOutbox outbox,
    ILogger<PaymentMessageWorker> logger) : BackgroundService
{
    private int subscribed;
    public bool IsReady => Volatile.Read(ref subscribed) == 1;

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        // Episodic reconnect budget: consecutive transport failures share one bounded
        // episode (max 3 attempts). A successful (re)connect resets the episode, so
        // spaced outages separated by healthy consumption never exhaust older history.
        // A sustained outage (connect never succeeds) exhausts after 3 attempts and
        // faults observably via LogCritical + throw; host/logging surfaces the terminal
        // state. 10s delay tolerates a short broker/app restart without a retry storm
        // while keeping the episode bounded (~20s before the terminal fault).
        const int maxConsecutiveFailures = 3;
        var consecutiveFailures = 0;
        for (;;)
        {
            try
            {
                var factory = RabbitBrokerSettings
                    .FromConfiguration(configuration, environment.IsDevelopment())
                    .CreateFactory();
                await using var connection = await factory.CreateConnectionAsync(stoppingToken);
                await using (var topology = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(topology, stoppingToken);
                // Successful (re)connect starts a new recovery episode.
                consecutiveFailures = 0;
                using var run = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
                await using var publisher = await ConfirmedPublisher.CreateAsync(connection, run.Token);
                await using var brokerMetrics = await BrokerQueueMetricsProbe.CreateAsync(
                    connection, RabbitTopologyV1.QueueFamily("payment.commands.v1"), run.Token);
                var brokerSampling = brokerMetrics.RunAsync(TimeSpan.FromSeconds(5), run.Token);
                var consumers = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1",
                    handler.HandleAsync, run.Token,
                    onSubscribed: () => Volatile.Write(ref subscribed, 1));
                var relay = RelayAsync(publisher, run.Token);
                try { await await Task.WhenAny(consumers, relay, brokerSampling); }
                finally {
                    Volatile.Write(ref subscribed, 0);
                    await run.CancelAsync();
                    try { await Task.WhenAll(consumers, relay, brokerSampling); } catch { /* Preserve original failure. */ }
                }
                throw new IOException("Payment messaging stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
            {
                Volatile.Write(ref subscribed, 0);
                consecutiveFailures++;
                if (consecutiveFailures >= maxConsecutiveFailures)
                {
                    logger.LogCritical(ex, "Payment message transport unrecoverable after {Count} consecutive failures; worker faulted.", consecutiveFailures);
                    throw;
                }
                logger.LogWarning(ex, "Payment message transport disconnected; reconnect attempt {Attempt}.", consecutiveFailures);
                await Task.Delay(TimeSpan.FromSeconds(10), stoppingToken);
            }
        }
    }
    private async Task RelayAsync(ConfirmedPublisher publisher, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            var hadWork = await outbox.DispatchOneAsync((message, token) => publisher.PublishAsync(
                RabbitTopologyV1.EventsExchange, "payment." + message.MessageType, message, token), ct);
            if (!publisher.IsOpen) throw new IOException("Payment publisher channel closed; reconnect required.");
            if (!hadWork) await Task.Delay(TimeSpan.FromMilliseconds(500), ct);
        }
    }
}
