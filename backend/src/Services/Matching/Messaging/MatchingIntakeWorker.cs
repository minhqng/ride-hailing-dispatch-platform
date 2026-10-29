using Matching.Application;
using RideHailing.Messaging;

namespace Matching.Messaging;

/// <summary>
/// Durable ordinary-request subscriber. The queue is declared by the shared
/// topology; ACK happens only after the intake transaction is durable.
/// </summary>
public sealed class MatchingIntakeWorker(IConfiguration configuration, IHostEnvironment environment,
    IServiceScopeFactory scopes, MatchingOrdinaryHealth health,
    ILogger<MatchingIntakeWorker> logger) : BackgroundService
{
    public const string Queue = "matching.intake.v1";

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        var delay = TimeSpan.FromSeconds(5);
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                var factory = RabbitBrokerSettings
                    .FromConfiguration(configuration, environment.IsDevelopment())
                    .CreateFactory();
                await using var connection = await factory.CreateConnectionAsync(stoppingToken);
                delay = TimeSpan.FromSeconds(5);
                await using (var channel = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(channel, stoppingToken);
                using var scope = scopes.CreateScope();
                var handler = scope.ServiceProvider.GetRequiredService<MatchingOrdinaryIntakeHandler>();
                try
                {
                    await ManualAckConsumer.RunAsync<RideRequested>(connection, Queue,
                        handler.HandleAsync, stoppingToken, onSubscribed: health.MarkConnected);
                }
                finally { health.MarkDisconnected(); }
                throw new IOException("Matching intake consumer stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex)
            {
                health.MarkDisconnected();
                logger.LogWarning(ex, "Matching intake broker unavailable; retrying in {Delay}.", delay);
                try { await Task.Delay(delay, stoppingToken); }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
                delay = TimeSpan.FromSeconds(Math.Min(60, delay.TotalSeconds * 2));
            }
        }
    }
}
