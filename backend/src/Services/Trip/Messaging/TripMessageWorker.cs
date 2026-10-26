using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Trip.Infrastructure.Persistence;

namespace Trip.Messaging;

public sealed class TripMessageWorker(IConfiguration configuration, IServiceScopeFactory scopes,
    ILogger<TripMessageWorker> logger) : BackgroundService
{
    private int connected;
    public bool IsReady => Volatile.Read(ref connected) == 3;

    private static async Task RelayAsync(DbContextOptions<TripDbContext> options, ConfirmedPublisher publisher, CancellationToken ct)
    {
        var relay = new TripOutbox(options);
        var recovery = new Trip.Application.TripWorkflowRecovery(options);
        var nextRecovery = DateTime.MinValue;
        while (!ct.IsCancellationRequested)
        {
            if (DateTime.UtcNow >= nextRecovery)
            {
                await recovery.ReconcileAsync(ct);
                await recovery.MarkOverdueAsync(DateTime.UtcNow, ct);
                nextRecovery = DateTime.UtcNow.AddSeconds(15);
            }
            if (!publisher.IsOpen) throw new IOException("Trip publisher channel closed.");
            if (!await relay.DispatchOneAsync((exchange, key, message, token) =>
                publisher.PublishAsync(exchange, key, message, token), ct))
                await Task.Delay(TimeSpan.FromMilliseconds(250), ct);
        }
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        for (var attempt = 1; ; attempt++)
        {
            using var run = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
            try
            {
                using var scope = scopes.CreateScope();
                var db = scope.ServiceProvider.GetRequiredService<TripDbContext>();
                await db.Database.MigrateAsync(run.Token);
                var factory = new ConnectionFactory
                {
                    HostName = configuration["Messaging:Host"] ?? "rabbitmq",
                    Port = configuration.GetValue("Messaging:Port", 5672),
                    UserName = configuration["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
                    Password = configuration["Messaging:Password"] ?? throw new InvalidOperationException("Broker password required."),
                    AutomaticRecoveryEnabled = false
                };
                await using var connection = await factory.CreateConnectionAsync(run.Token);
                await using (var channel = await connection.CreateChannelAsync(cancellationToken: run.Token))
                    await RabbitTopologyV1.DeclareAsync(channel, run.Token);
                var handler = scope.ServiceProvider.GetRequiredService<TripMessageHandler>();
                await using var publisher = await ConfirmedPublisher.CreateAsync(connection, run.Token);
                var consumers = new[] { "trip.driver.events.v1", "trip.matching.events.v1", "trip.payment.events.v1" }
                    .Select(queue => ManualAckConsumer.RunAsync<JsonElement>(connection, queue, handler.HandleAsync, run.Token,
                        onSubscribed: () => Interlocked.Increment(ref connected))).Append(RelayAsync(
                        scope.ServiceProvider.GetRequiredService<DbContextOptions<TripDbContext>>(), publisher, run.Token)).ToArray();
                try { await await Task.WhenAny(consumers); }
                finally
                {
                    Volatile.Write(ref connected, 0);
                    await run.CancelAsync();
                    try { await Task.WhenAll(consumers); } catch { /* Original failure propagates. */ }
                    Volatile.Write(ref connected, 0);
                }
                throw new IOException("Trip consumer stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception) when (attempt < 3 && !stoppingToken.IsCancellationRequested)
            {
                Volatile.Write(ref connected, 0);
                logger.LogWarning("Trip broker disconnected; reconnect attempt {Attempt}.", attempt);
                await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
            }
        }
    }
}
