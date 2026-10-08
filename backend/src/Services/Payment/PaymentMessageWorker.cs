using RabbitMQ.Client;
using RideHailing.Messaging;

namespace Payment;

public sealed class PaymentMessageWorker(IConfiguration configuration, PaymentMessageHandler handler,
    ILogger<PaymentMessageWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        for (var attempt = 1; ; attempt++)
        {
            try
            {
                var factory = new ConnectionFactory {
                    HostName = configuration["Messaging:Host"] ?? "rabbitmq",
                    UserName = configuration["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
                    Password = configuration["Messaging:Password"] ?? throw new InvalidOperationException("Broker password required."),
                    AutomaticRecoveryEnabled = false
                };
                await using var connection = await factory.CreateConnectionAsync(stoppingToken);
                await using (var topology = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(topology, stoppingToken);
                await ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", handler.HandleAsync, stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception) when (attempt < 3 && !stoppingToken.IsCancellationRequested)
            {
                logger.LogWarning("Payment message transport disconnected; reconnect attempt {Attempt}.", attempt);
                await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
            }
        }
    }
}
