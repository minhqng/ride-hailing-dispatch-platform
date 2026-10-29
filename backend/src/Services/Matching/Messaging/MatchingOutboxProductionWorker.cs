using Matching.Infrastructure.Persistence;
using RideHailing.Messaging;

namespace Matching.Messaging;

public sealed class MatchingOutboxHealth
{
    private int connected;
    public bool Connected => Volatile.Read(ref connected) == 1;
    public void MarkConnected() => Interlocked.Exchange(ref connected, 1);
    public void MarkDisconnected() => Interlocked.Exchange(ref connected, 0);
}

/// <summary>
/// Production publisher for Matching-owned terminal intents. The isolated
/// test relay remains a separate sink; this worker uses the real broker
/// contract and only a positive publisher confirm settles the outbox row.
/// </summary>
public sealed class MatchingOutboxProductionWorker(IConfiguration configuration, IHostEnvironment environment,
    MatchingOutboxStore store, MatchingOutboxHealth health,
    ILogger<MatchingOutboxProductionWorker> logger) : BackgroundService
{
    private readonly string workerId = "matching-outbox-" + Guid.NewGuid().ToString("N");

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
                await using (var channel = await connection.CreateChannelAsync(cancellationToken: stoppingToken))
                    await RabbitTopologyV1.DeclareAsync(channel, stoppingToken);
                await using var publisher = await ConfirmedPublisher.CreateAsync(connection, stoppingToken);
                health.MarkConnected();
                delay = TimeSpan.FromSeconds(5);
                try
                {
                    Guid? cursor = null;
                    while (!stoppingToken.IsCancellationRequested)
                    {
                        if (!publisher.IsOpen) throw new IOException("Matching outbox publisher channel closed.");
                        var page = await store.ClaimEligibleAsync(workerId, 1, cursor,
                            MatchingRelayEligibility.OwnedEvents, stoppingToken);
                        cursor = page.Cursor;
                        if (page.Claim is not { } row)
                        {
                            // A null cursor means the scan wrapped; only then is
                            // there genuinely no eligible work in this pass.
                            if (cursor is null)
                                await Task.Delay(TimeSpan.FromMilliseconds(250), stoppingToken);
                            continue;
                        }
                        var envelope = MatchingRelayEligibility.Read(row, MatchingRelayEligibility.OwnedEvents);
                        var routingKey = MatchingRelayEligibility.RoutingKey(row.MessageType);
                        var outcome = envelope is null || routingKey is null
                            ? PublishOutcome.Unknown
                            : await publisher.PublishAsync(RabbitTopologyV1.EventsExchange,
                                routingKey, envelope, stoppingToken);
                        // Unknown intentionally retains the lease: the broker
                        // may already have the message. Only a confirm settles.
                        if (outcome == PublishOutcome.Unknown || stoppingToken.IsCancellationRequested) continue;
                        await store.SettleAsync(row.MessageId, workerId, row.LeaseToken!.Value, outcome,
                            outcome == PublishOutcome.Confirmed ? null : "broker-" + outcome, stoppingToken);
                    }
                }
                finally { health.MarkDisconnected(); }
                throw new IOException("Matching outbox publisher stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex)
            {
                health.MarkDisconnected();
                logger.LogWarning(ex, "Matching outbox broker unavailable; retrying in {Delay}.", delay);
                try { await Task.Delay(delay, stoppingToken); }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
                delay = TimeSpan.FromSeconds(Math.Min(60, delay.TotalSeconds * 2));
            }
        }
    }
}
