using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Matching.Application;
using Matching.Infrastructure.Persistence;

namespace Matching.Messaging;

/// <summary>
/// Production consumer for Trip's replacement command. Matching never trusts
/// the envelope alone: it reconstructs the superseded attempt from its OWN
/// durable RESERVED row, then asks Trip for permission and independently
/// observes Driver's exact release through the intake service.
/// </summary>
public sealed class MatchingReplacementHandler(DbContextOptions<MatchingDbContext> options,
    RideRequestedIntakeService intake)
{
    public async Task HandleAsync(MessageEnvelopeV1<RideRequested> message, CancellationToken ct)
    {
        var payload = message.Payload;
        if (message.MessageType != "RideRequested" || payload is null)
            throw new MessageHandlingException(FailureClass.PermanentSchema);
        // Ordinary round zero uses ride.requested and is owned by
        // matching.intake.v1. Acknowledge a misrouted duplicate here instead
        // of dead-lettering an otherwise valid admission.
        if (payload.MatchingRound == 0) return;
        if (payload.TripId == Guid.Empty || payload.MatchingRound < 1 ||
            message.AggregateVersion is null ||
            !Guid.TryParse(message.AggregateId, out var aggregateId) || aggregateId != payload.TripId ||
            !Guid.TryParse(message.CausationId, out var sourceOperation) ||
            sourceOperation == Guid.Empty)
            throw new MessageHandlingException(FailureClass.PermanentSchema);

        var oldRound = payload.MatchingRound - 1;
        await using var db = new MatchingDbContext(options);
        var attempts = await db.MatchingAttempts.AsNoTracking()
            .Where(x => x.TripId == payload.TripId && x.MatchingRound == oldRound &&
                x.Status == MatchingAttemptStatuses.Reserved)
            .ToListAsync(ct);
        if (attempts.Count != 1)
        {
            // Zero can be a race with the reservation commit. It retries under
            // the bounded policy and then dead-letters visibly. More than one
            // is a contradictory lineage; the unique round-claim index makes
            // that unreachable today, so this stays defense-in-depth.
            throw new MessageHandlingException(attempts.Count == 0
                ? FailureClass.TransientDependency : FailureClass.DomainConflict);
        }

        var attempt = attempts[0];
        var request = new ReplacementRoundRequest(new ClaimedAttempt(attempt.TripId,
            attempt.MatchingRound, attempt.Ordinal, attempt.DriverId, attempt.ReservationId,
            attempt.ObservedDriverVersion), payload.MatchingRound, sourceOperation,
            message.AggregateVersion.Value);

        var outcome = await intake.AcceptReplacementAsync(message, request, ct);
        if (outcome.AckEligible) return;
        throw outcome.Kind switch
        {
            IntakeKind.Invalid => new MessageHandlingException(FailureClass.PermanentSchema, outcome.Reason),
            IntakeKind.Conflict => new MessageHandlingException(FailureClass.DomainConflict, outcome.Reason),
            _ => new MessageHandlingException(FailureClass.TransientDependency, outcome.Reason),
        };
    }
}

public sealed class MatchingReplacementHealth
{
    private int connected;
    public bool Connected => Volatile.Read(ref connected) == 1;
    public void MarkConnected() => Interlocked.Exchange(ref connected, 1);
    public void MarkDisconnected() => Interlocked.Exchange(ref connected, 0);
}

public sealed class MatchingReplacementWorker(IConfiguration configuration, IHostEnvironment environment,
    IServiceScopeFactory scopes, MatchingReplacementHealth health,
    ILogger<MatchingReplacementWorker> logger) : BackgroundService
{
    public const string Queue = "matching.commands.v1";

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        for (var attempt = 1; ; attempt++)
        {
            using var run = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
            try
            {
                var factory = RabbitBrokerSettings
                    .FromConfiguration(configuration, environment.IsDevelopment())
                    .CreateFactory();
                await using var connection = await factory.CreateConnectionAsync(run.Token);
                await using (var channel = await connection.CreateChannelAsync(cancellationToken: run.Token))
                    await RabbitTopologyV1.DeclareAsync(channel, run.Token);
                using var scope = scopes.CreateScope();
                var handler = scope.ServiceProvider.GetRequiredService<MatchingReplacementHandler>();
                try
                {
                    // Readiness flips only once the broker has confirmed the
                    // subscription; an open TCP connection alone is not proof.
                    await ManualAckConsumer.RunAsync<RideRequested>(connection, Queue,
                        handler.HandleAsync, run.Token, onSubscribed: health.MarkConnected);
                }
                finally { health.MarkDisconnected(); }
                throw new IOException("Matching replacement consumer stopped unexpectedly.");
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex) when (attempt < 3 && !stoppingToken.IsCancellationRequested)
            {
                health.MarkDisconnected();
                logger.LogWarning(ex, "Matching replacement broker disconnected; reconnect attempt {Attempt}.", attempt);
                await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
            }
        }
    }
}
