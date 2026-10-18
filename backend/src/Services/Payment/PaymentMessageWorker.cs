using RabbitMQ.Client;
using RideHailing.Messaging;

namespace Payment;

public sealed class PaymentMessageWorker(IConfiguration configuration, PaymentMessageHandler handler,
    Payment.Persistence.PaymentOutbox outbox,
    ILogger<PaymentMessageWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        for (var attempt = 1; ; attempt++)
        {
            try
            {
                var factory = new ConnectionFactory {
                    Port = configuration.GetValue("Messaging:Port", 5672),
                    HostName = configuration["Messaging:Host"] ?? "rabbitmq",
                    UserName = configuration["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
                    Password = configuration["Messaging:Password"] ?? throw new InvalidOperationException("Broker password required."),
                    AutomaticRecoveryEnabled = false
                };
                await using var connection = await factory.CreateConnectionAsync(stoppingToken);
                await using (var topology = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(topology, stoppingToken);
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
            catch (Exception) when (attempt < 3 && !stoppingToken.IsCancellationRequested)
            {
                logger.LogWarning("Payment message transport disconnected; reconnect attempt {Attempt}.", attempt);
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
