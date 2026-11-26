extern alias MatchingSvc;

using System.Text.Json;
using DotNet.Testcontainers.Builders;
using DotNet.Testcontainers.Containers;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure.Persistence;
using MatchingSvc::Matching.Messaging;
using Microsoft.EntityFrameworkCore;
using RabbitMQ.Client;
using RabbitMQ.Client.Events;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;

namespace DriverMatching.Integration;

/// <summary>
/// W14 broker-failure identity evidence: the production ordinary-intake
/// handler commits to real PostgreSQL, its transport dies before ACK, and the
/// real broker redelivers the same message. The replay must keep exactly one
/// receipt/input/round and must not mint reservation identity.
/// </summary>
public sealed class MatchingBrokerRedeliveryTests : IAsyncLifetime
{
    private const string BrokerUser = "w14_redelivery";
    private readonly string brokerPassword = Guid.NewGuid().ToString("N");
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private IContainer broker = null!;
    private DbContextOptions<MatchingDbContext> options = null!;

    public async Task InitializeAsync()
    {
        await postgres.StartAsync();
        options = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(postgres.GetConnectionString()).Options;
        await using (var db = new MatchingDbContext(options)) await db.Database.MigrateAsync();
        broker = new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", BrokerUser)
            .WithEnvironment("RABBITMQ_DEFAULT_PASS", brokerPassword)
            .WithPortBinding(5672, true)
            .WithWaitStrategy(Wait.ForUnixContainer().UntilMessageIsLogged("Server startup complete"))
            .Build();
        await broker.StartAsync();
    }

    private ConnectionFactory Factory() => new()
    {
        HostName = broker.Hostname,
        Port = broker.GetMappedPublicPort(5672),
        VirtualHost = "/",
        UserName = BrokerUser,
        Password = brokerPassword,
        AutomaticRecoveryEnabled = false
    };

    [Fact]
    public async Task Consumer_restart_before_ACK_redelivers_and_keeps_one_intake_identity()
    {
        var factory = Factory();
        await using (var admin = await factory.CreateConnectionAsync())
        await using (var topology = await admin.CreateChannelAsync())
            await RabbitTopologyV1.DeclareAsync(topology);

        var tripId = Guid.NewGuid();
        var messageId = Guid.NewGuid();
        var envelope = new MessageEnvelopeV1<RideRequested>(
            messageId, "RideRequested", MessageEnvelopeV1<RideRequested>.CurrentSchemaVersion,
            DateTimeOffset.UtcNow, "w14-redelivery", Guid.NewGuid().ToString("D"),
            tripId.ToString("D"), 1, new RideRequested(tripId, 0, 10.762, 106.682));
        var intake = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, TimeProvider.System);
        var handler = new MatchingOrdinaryIntakeHandler(intake);

        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(90));
        await using var publisherConnection = await factory.CreateConnectionAsync();
        await using var publisher = await ConfirmedPublisher.CreateAsync(publisherConnection);

        // First delivery: the durable intake commits, then the transport is
        // closed while the message is still unacknowledged.
        var committed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var subscribed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await using var consumerConnection = await factory.CreateConnectionAsync();
        var run = ManualAckConsumer.RunAsync<RideRequested>(consumerConnection, "matching.intake.v1",
            async (message, ct) =>
            {
                await handler.HandleAsync(message, ct);
                committed.TrySetResult();
                await Task.Delay(Timeout.Infinite, ct);
            }, deadline.Token, onSubscribed: () => subscribed.TrySetResult());
        await subscribed.Task.WaitAsync(deadline.Token);
        Assert.Equal(PublishOutcome.Confirmed,
            await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "ride.requested", envelope, deadline.Token));
        await committed.Task.WaitAsync(deadline.Token);

        await using (var db = new MatchingDbContext(options))
        {
            Assert.Equal(1, await db.MatchingInputs.CountAsync(x => x.TripId == tripId, deadline.Token));
            Assert.Equal(1, await db.MatchingRounds.CountAsync(x => x.TripId == tripId, deadline.Token));
            Assert.Equal(1, await db.MatchingReceipts.CountAsync(x => x.TripId == tripId, deadline.Token));
            Assert.Equal(0, await db.MatchingAttempts.CountAsync(x => x.TripId == tripId, deadline.Token));
        }

        await consumerConnection.CloseAsync();
        await Assert.ThrowsAnyAsync<Exception>(() => run);

        // The real broker returns the committed-but-unacked message.
        await using var replayConnection = await factory.CreateConnectionAsync();
        await using var replayChannel = await replayConnection.CreateChannelAsync(cancellationToken: deadline.Token);
        await replayChannel.BasicQosAsync(0, 10, false, deadline.Token);
        var replayed = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var consumer = new AsyncEventingBasicConsumer(replayChannel);
        consumer.ReceivedAsync += async (_, delivery) =>
        {
            try
            {
                var message = JsonSerializer.Deserialize<MessageEnvelopeV1<RideRequested>>(
                    delivery.Body.ToArray(), new JsonSerializerOptions(JsonSerializerDefaults.Web));
                Assert.NotNull(message);
                await handler.HandleAsync(message, deadline.Token);
                await replayChannel.BasicAckAsync(delivery.DeliveryTag, false, deadline.Token);
                replayed.TrySetResult(delivery.Redelivered);
            }
            catch (Exception error) { replayed.TrySetException(error); }
        };
        await replayChannel.BasicConsumeAsync("matching.intake.v1", autoAck: false,
            consumer: consumer, cancellationToken: deadline.Token);
        Assert.True(await replayed.Task.WaitAsync(deadline.Token), "broker must redeliver with redelivered=true");

        await using var verify = new MatchingDbContext(options);
        var input = await verify.MatchingInputs.AsNoTracking()
            .SingleAsync(x => x.TripId == tripId, deadline.Token);
        var round = await verify.MatchingRounds.AsNoTracking()
            .SingleAsync(x => x.TripId == tripId, deadline.Token);
        var receipt = await verify.MatchingReceipts.AsNoTracking()
            .SingleAsync(x => x.TripId == tripId, deadline.Token);
        Assert.Equal(messageId, receipt.MessageId);
        Assert.Equal(input.MessageId, receipt.MessageId);
        Assert.Equal(messageId, input.MessageId);
        Assert.Equal("PROCESSING", round.Status);
        Assert.Null(round.WinningReservationId);
        Assert.Equal(0, await verify.MatchingAttempts.CountAsync(x => x.TripId == tripId, deadline.Token));
        Assert.Equal(0, await verify.MatchingOutbox.CountAsync(x => x.TripId == tripId, deadline.Token));
    }

    public async Task DisposeAsync()
    {
        if (broker is not null) await broker.DisposeAsync();
        await postgres.DisposeAsync();
    }
}
