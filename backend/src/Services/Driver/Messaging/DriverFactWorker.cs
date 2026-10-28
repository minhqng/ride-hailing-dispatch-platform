using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Driver.Messaging;

public sealed class DriverFactWorker(IConfiguration config, IHostEnvironment environment,
    DriverFactRelayHealth health, ILogger<DriverFactWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var factory = RabbitBrokerSettings
            .FromConfiguration(config, environment.IsDevelopment())
            .CreateFactory();
        var options = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(config.GetConnectionString(DriverDbContext.ConnectionStringName)).Options;
        try
        {
            while (!ct.IsCancellationRequested)
            {
                try
                {
                    await using var connection = await factory.CreateConnectionAsync(ct);
                    await using var publisher = await ConfirmedPublisher.CreateAsync(connection, ct);
                    health.MarkConnected();
                    var relay = new DriverFactRelay(new DriverOutboxStore(options, TimeProvider.System, new(5, TimeSpan.FromSeconds(30), TimeSpan.FromSeconds(5))));
                    // Topology/ACL provisioning is a deployment precondition; this
                    // restricted producer never grants itself broker privileges.
                    while (!ct.IsCancellationRequested)
                    {
                        if (!publisher.IsOpen) throw new IOException("Broker channel closed.");
                        if (!await relay.DispatchOneAsync(publisher.PublishAsync, ct)) await Task.Delay(250, ct);
                    }
                }
                catch (Exception) when (!ct.IsCancellationRequested)
                {
                    health.MarkDisconnected();
                    logger.LogWarning("Driver fact transport unavailable; durable leases and identities retained.");
                    await Task.Delay(TimeSpan.FromSeconds(5), ct);
                }
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
        finally { health.MarkDisconnected(); }
    }
}
