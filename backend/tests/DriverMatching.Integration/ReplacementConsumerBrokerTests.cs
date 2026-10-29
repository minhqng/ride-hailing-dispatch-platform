extern alias MatchingSvc;

using System.Text;
using System.Text.Json;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure;
using MatchingSvc::Matching.Infrastructure.Persistence;
using MatchingSvc::Matching.Messaging;
using Microsoft.EntityFrameworkCore;
using RabbitMQ.Client;
using RideHailing.Messaging;

namespace DriverMatching.Integration;

// #92: real broker proof for the replacement consumer. The Trip outbox
// publishes a RideRequested command to matching.commands.v1; this test runs
// the REAL ManualAckConsumer with the REAL MatchingReplacementHandler over a
// real RabbitMQ container, then asserts the durable business effect. Denied
// commands must be transferred durably to .rejected and never create a round.
public sealed class ReplacementConsumerBrokerTests(RelayBrokerFixture fixture)
    : IClassFixture<RelayBrokerFixture>
{
    private const string Queue = "matching.commands.v1";
    private static readonly DateTimeOffset T0 = new(2026, 10, 8, 12, 0, 0, TimeSpan.Zero);
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

    private readonly ManualClock clock = new(T0);

    private sealed class ManualClock(DateTimeOffset now) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => now;
    }

    private sealed class FixedDiscovery(RawCandidate candidate) : ICandidateDiscoverySource
    {
        public Task<DiscoveryOutcome> DiscoverAsync(double latitude, double longitude,
            MatchingPolicy policy, DateTime evaluatedAtUtc, CancellationToken ct = default) =>
            Task.FromResult<DiscoveryOutcome>(new DiscoveryOutcome.Discovered(
                [candidate with { LocationCapturedAtUtc = evaluatedAtUtc.AddSeconds(-10) }],
                CorruptExcluded: 0, QueryDuration: TimeSpan.FromMilliseconds(3)));
    }

    private static ClaimedAttempt NewAttempt(Guid tripId, int round, string driverId, Guid reservation) =>
        new(tripId, round, 0, driverId, reservation, 7);

    private sealed class StubAuthority(ClaimedAttempt old, DateTime releasedAt) : ITripReplacementAuthority
    {
        public bool Deny { get; set; }
        public Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct) =>
            Task.FromResult(Deny || request.SupersededAttempt != old
                ? ReplacementAuthorityCheck.Denied
                : ReplacementAuthorityCheck.Grant(new ReplacementRoundPermission(request,
                    new ExactReleaseObservation(request.SupersededAttempt, releasedAt))));
    }

    private sealed class StubDriver(ClaimedAttempt old, DateTime releasedAt) : IDriverReservationAuthority
    {
        public bool Mismatch { get; set; }
        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct) =>
            Task.FromResult<ReservationQueryReply>(identity != old || Mismatch
                ? new ReservationQueryReply.HistoricallyReleased(identity.DriverId, identity.TripId,
                    identity.ReservationId, releasedAt.AddTicks(1))
                : new ReservationQueryReply.HistoricallyReleased(old.DriverId, old.TripId,
                    old.ReservationId, releasedAt));
        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct) =>
            throw new InvalidOperationException("Replacement evidence never reserves.");
    }

    private async Task<ClaimedAttempt> SeedReservedAsync(DbContextOptions<MatchingDbContext> options)
    {
        var tripId = Guid.NewGuid();
        var round = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(
            await new MatchingRoundService(options,
                new FixedDiscovery(new RawCandidate("old-driver", 30, "AVAILABLE", 7,
                    T0.UtcDateTime.AddSeconds(-10), null)),
                MatchingPolicy.Default, clock).GetOrCreateAsync(tripId, 4, 10, 106));
        var attempt = Assert.Single(round.Attempts);
        var old = NewAttempt(round.TripId, 4, attempt.DriverId, attempt.ReservationId);
        await using var db = new MatchingDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE matching_attempts SET status = 'RESERVED', updated_at = {T0.UtcDateTime}
            WHERE trip_id = {old.TripId} AND matching_round = {old.MatchingRound} AND ordinal = {old.Ordinal}
            """);
        return old;
    }

    private static MessageEnvelopeV1<RideRequested> Message(ClaimedAttempt old, long tripVersion, Guid source) =>
        new(Guid.NewGuid(), "RideRequested", 1, T0, "replacement-broker", source.ToString("D"),
            old.TripId.ToString("D"), tripVersion, new(old.TripId, old.MatchingRound + 1, 10.7, 106.6));

    private sealed record ConsumerRun(Task Run, CancellationTokenSource Stop, TaskCompletionSource Subscribed,
        TaskCompletionSource<int> Acknowledged) : IAsyncDisposable
    {
        public async ValueTask DisposeAsync()
        {
            Stop.Cancel();
            try { await Run.WaitAsync(TimeSpan.FromSeconds(10)); }
            catch (OperationCanceledException) { }
            catch (IOException) { }
            Stop.Dispose();
        }
    }

    private static async Task<ConsumerRun> ConsumeAsync(IConnection connection,
        MatchingReplacementHandler handler)
    {
        var stop = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var subscribed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var acknowledged = new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        var count = 0;
        var run = ManualAckConsumer.RunAsync<RideRequested>(connection, Queue, handler.HandleAsync, stop.Token,
            onAcknowledged: () => { if (Interlocked.Increment(ref count) == 1) acknowledged.TrySetResult(count); },
            onSubscribed: () => subscribed.TrySetResult());
        await subscribed.Task.WaitAsync(TimeSpan.FromSeconds(10));
        return new(run, stop, subscribed, acknowledged);
    }

    private static async Task PublishAsync(IChannel channel, MessageEnvelopeV1<RideRequested> message)
    {
        var properties = new BasicProperties
        {
            Persistent = true,
            ContentType = "application/json",
            MessageId = message.MessageId.ToString("D"),
            Type = message.MessageType,
            CorrelationId = message.CorrelationId,
        };
        var body = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(message, Web));
        await channel.BasicPublishAsync(RabbitTopologyV1.CommandsExchange, "matching.ride-requested",
            mandatory: true, properties, body);
    }

    private static async Task PurgeAsync(IChannel channel)
    {
        foreach (var queue in new[] { Queue, Queue + ".retry", Queue + ".rejected", Queue + ".dead" })
            await channel.QueuePurgeAsync(queue);
    }

    [Fact]
    public async Task Real_consumer_acks_the_command_and_persists_one_replacement_round()
    {
        var options = await fixture.MatchingAsync();
        var old = await SeedReservedAsync(options);
        var releasedAt = T0.UtcDateTime.AddMinutes(1);
        var authority = new StubAuthority(old, releasedAt);
        var intake = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, clock,
            authority, new RescueCleanupObserver(new StubDriver(old, releasedAt)));
        var handler = new MatchingReplacementHandler(options, intake);
        var message = Message(old, tripVersion: 11, source: Guid.NewGuid());

        await using var connection = await fixture.ConnectAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await PurgeAsync(channel);
        await using var consumer = await ConsumeAsync(connection, handler);

        await PublishAsync(channel, message);
        await consumer.Acknowledged.Task.WaitAsync(TimeSpan.FromSeconds(15));

        await using var db = new MatchingDbContext(options);
        Assert.True(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
        var input = await db.MatchingInputs.AsNoTracking().SingleAsync(x => x.TripId == old.TripId);
        Assert.Equal(5, input.MatchingRound);
        Assert.NotNull(input.RescueAdmissionJson);
        Assert.Single(await db.MatchingReceipts.Where(x => x.TripId == old.TripId).ToListAsync());

        // Same transport identity replays the durable receipt: still one
        // logical round and no duplicate effect.
        await PublishAsync(channel, message);
        await Task.Delay(500);
        Assert.Single(await db.MatchingReceipts.Where(x => x.TripId == old.TripId).ToListAsync());
        Assert.Equal(2, await db.MatchingRounds.CountAsync(x => x.TripId == old.TripId));
        Assert.Null(await channel.BasicGetAsync(Queue, autoAck: true));
    }

    [Fact]
    public async Task Real_consumer_rejects_a_denied_command_without_creating_a_round()
    {
        var options = await fixture.MatchingAsync();
        var old = await SeedReservedAsync(options);
        var releasedAt = T0.UtcDateTime.AddMinutes(1);
        var authority = new StubAuthority(old, releasedAt) { Deny = true };
        var intake = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, clock,
            authority, new RescueCleanupObserver(new StubDriver(old, releasedAt)));
        var handler = new MatchingReplacementHandler(options, intake);

        await using var connection = await fixture.ConnectAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await PurgeAsync(channel);
        await using var consumer = await ConsumeAsync(connection, handler);

        await PublishAsync(channel, Message(old, tripVersion: 11, source: Guid.NewGuid()));

        BasicGetResult? rejected = null;
        for (var i = 0; i < 150 && rejected is null; i++)
        {
            await Task.Delay(100);
            rejected = await channel.BasicGetAsync(Queue + ".rejected", autoAck: true);
        }

        await using var db = new MatchingDbContext(options);
        Assert.False(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
        Assert.False(await db.MatchingReceipts.AnyAsync(x => x.TripId == old.TripId));
        Assert.NotNull(rejected);
        Assert.Null(await channel.BasicGetAsync(Queue, autoAck: true));
    }
}
