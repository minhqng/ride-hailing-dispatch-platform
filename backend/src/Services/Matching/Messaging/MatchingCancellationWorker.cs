using Matching.Application;
using RideHailing.Messaging;

namespace Matching.Messaging;

/// <summary>
/// Trip-authored cancellation fact. It is durable evidence, not a denial
/// inference: the handler records the source version and can terminalize the
/// round only when no remote attempt still needs exact reconciliation.
/// </summary>
public sealed record MatchingCancellationRequested(Guid TripId, int MatchingRound, string Reason);

public sealed class MatchingCancellationHandler(ProgressiveMatchingService workflow)
{
    public async Task HandleAsync(MessageEnvelopeV1<MatchingCancellationRequested> message,
        CancellationToken ct)
    {
        var payload = message.Payload;
        if (message.MessageType != "MatchingCancellationRequested" || payload is null ||
            payload.TripId == Guid.Empty || payload.MatchingRound < 0 ||
            message.AggregateId != payload.TripId.ToString("D") ||
            message.AggregateVersion is null or < 1 ||
            string.IsNullOrWhiteSpace(payload.Reason) || payload.Reason.Length > 128)
            throw new MessageHandlingException(FailureClass.PermanentSchema);

        var outcome = await workflow.CancelFromTripAsync(payload.TripId, payload.MatchingRound,
            message.AggregateVersion.Value, ct, message.MessageId, payload.Reason);
        if (outcome.Kind is "CANCELLED" or "AWAITING_RECONCILIATION" or "TERMINAL" or "DEFERRED" or
            "STALE_SOURCE_VERSION" or "INPUT_NOT_FOUND_OR_LEGACY") return;
        throw outcome.Kind == "INVALID"
            ? new MessageHandlingException(FailureClass.PermanentSchema, outcome.Kind)
            : new MessageHandlingException(FailureClass.TransientDependency, outcome.Kind);
    }
}

public sealed class MatchingCancellationHealth
{
    private int connected;
    public bool Connected => Volatile.Read(ref connected) == 1;
    public void MarkConnected() => Interlocked.Exchange(ref connected, 1);
    public void MarkDisconnected() => Interlocked.Exchange(ref connected, 0);
}

public sealed class MatchingCancellationWorker(IConfiguration configuration, IHostEnvironment environment,
    IServiceScopeFactory scopes, MatchingCancellationHealth health,
    ILogger<MatchingCancellationWorker> logger) : BackgroundService
{
    public const string Queue = "matching.cancellation.v1";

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
                var handler = scope.ServiceProvider.GetRequiredService<MatchingCancellationHandler>();
                try
                {
                    await ManualAckConsumer.RunAsync<MatchingCancellationRequested>(connection, Queue,
                        handler.HandleAsync, stoppingToken, onSubscribed: health.MarkConnected);
                }
                finally { health.MarkDisconnected(); }
                throw new IOException("Matching cancellation consumer stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex)
            {
                health.MarkDisconnected();
                logger.LogWarning(ex, "Matching cancellation broker unavailable; retrying in {Delay}.", delay);
                try { await Task.Delay(delay, stoppingToken); }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
                delay = TimeSpan.FromSeconds(Math.Min(60, delay.TotalSeconds * 2));
            }
        }
    }
}
