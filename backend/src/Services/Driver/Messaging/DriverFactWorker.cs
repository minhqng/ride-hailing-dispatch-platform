using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RabbitMQ.Client;
using RideHailing.Messaging;

namespace Driver.Messaging;

public sealed class DriverFactWorker(IConfiguration config, IHostEnvironment environment, ILogger<DriverFactWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var host = config["Messaging:Host"] ?? throw new InvalidOperationException("Broker host required.");
        var tls = config.GetValue("Messaging:Tls", !environment.IsDevelopment());
        if (!environment.IsDevelopment() && !tls) throw new InvalidOperationException("Production broker requires TLS.");
        var factory = new ConnectionFactory
        {
            HostName = host, Port = config.GetValue("Messaging:Port", tls ? 5671 : 5672),
            VirtualHost = config["Messaging:VirtualHost"] ?? throw new InvalidOperationException("Broker vhost required."),
            UserName = config["Messaging:Username"] ?? throw new InvalidOperationException("Broker user required."),
            Password = config["Messaging:Password"] ?? throw new InvalidOperationException("Broker credential required."),
            Ssl = new SslOption { Enabled = tls, ServerName = host }, AutomaticRecoveryEnabled = false
        };
        var options = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(config.GetConnectionString(DriverDbContext.ConnectionStringName)).Options;
        try
        {
            while (!ct.IsCancellationRequested)
            {
                try
                {
                    await using var connection = await factory.CreateConnectionAsync(ct);
                    await using var publisher = await ConfirmedPublisher.CreateAsync(connection, ct);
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
                    logger.LogWarning("Driver fact transport unavailable; durable leases and identities retained.");
                    await Task.Delay(TimeSpan.FromSeconds(5), ct);
                }
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
    }
}
