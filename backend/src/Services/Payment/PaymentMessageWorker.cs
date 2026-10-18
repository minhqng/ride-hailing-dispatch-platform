using RabbitMQ.Client;
using RideHailing.Messaging;

namespace Payment;

public sealed class PaymentMessageWorker(IConfiguration configuration, PaymentMessageHandler handler,
    Payment.Persistence.PaymentOutbox outbox,
    ILogger<PaymentMessageWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        // Episodic reconnect budget: consecutive transport failures share one bounded
        // episode (max 3 attempts). A successful (re)connect resets the episode, so
        // spaced outages separated by healthy consumption never exhaust older history.
        // A sustained outage (connect never succeeds) exhausts after 3 attempts and
        // faults observably via LogCritical + throw; host/logging surfaces the terminal
        // state. 5s delay prevents a hot reconnect loop / retry storm.
        const int maxConsecutiveFailures = 3;
        var consecutiveFailures = 0;
        for (;;)
        {
            try
            {
                var factory = new ConnectionFactory {
                    HostName = configuration["Messaging:Host"] ?? "rabbitmq",
                    Port = int.TryParse(configuration["Messaging:Port"], out var port) ? port : AmqpTcpEndpoint.UseDefaultPort,
                    UserName = configuration["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
                    Password = configuration["Messaging:Password"] ?? throw new InvalidOperationException("Broker password required."),
                    AutomaticRecoveryEnabled = false
                };
                await using var connection = await factory.CreateConnectionAsync(stoppingToken);
                await using (var topology = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(topology, stoppingToken);
                // Successful (re)connect starts a new recovery episode.
                consecutiveFailures = 0;
                using var run = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
                await using var publisher = await ConfirmedPublisher.CreateAsync(connection, run.Token);
                var consumers = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", handler.HandleAsync, run.Token);
                var relay = RelayAsync(publisher, run.Token);
                try { await await Task.WhenAny(consumers, relay); }
                finally {
                    await run.CancelAsync();
                    try { await Task.WhenAll(consumers, relay); } catch { /* Preserve original failure. */ }
                }
                throw new IOException("Payment messaging stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
            {
                consecutiveFailures++;
                if (consecutiveFailures >= maxConsecutiveFailures)
                {
                    logger.LogCritical(ex, "Payment message transport unrecoverable after {Count} consecutive failures; worker faulted.", consecutiveFailures);
                    throw;
                }
                logger.LogWarning(ex, "Payment message transport disconnected; reconnect attempt {Attempt}.", consecutiveFailures);
                await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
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
