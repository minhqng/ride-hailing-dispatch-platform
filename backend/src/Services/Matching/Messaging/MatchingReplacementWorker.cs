using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Matching.Application;
using Matching.Infrastructure.Persistence;

namespace Matching.Messaging;

/// <summary>
/// Production consumer for Trip's replacement command. The envelope alone is not trusted: the
/// superseded attempt is rebuilt from Matching's own durable RESERVED row, then Trip permission
/// is requested and Driver's exact release is observed through the intake service.
/// </summary>
public sealed class MatchingReplacementHandler(DbContextOptions<MatchingDbContext> options,
    RideRequestedIntakeService intake)
{
    public async Task HandleAsync(MessageEnvelopeV1<RideRequested> message, CancellationToken ct)
    {
        var payload = message.Payload;
        if (message.MessageType != "RideRequested" || payload is null)
            throw new MessageHandlingException(FailureClass.PermanentSchema);
        // Round zero uses ride.requested and belongs to matching.intake.v1; acknowledge a
        // misrouted duplicate instead of dead-lettering a valid admission.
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
            // Zero can race the reservation commit: retry under the bounded policy, then
            // dead-letter. More than one is a contradictory lineage, unreachable today because
            // of the unique round-claim index.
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
                    // Readiness flips once the broker confirms the subscription.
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
