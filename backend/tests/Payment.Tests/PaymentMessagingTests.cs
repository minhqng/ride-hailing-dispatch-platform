using System.Diagnostics;
using Payment.Persistence;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;

namespace Payment.Tests;

public sealed class PaymentMessagingTests(PaymentFixture database) : IClassFixture<PaymentFixture>
{
    [Fact]
    public async Task Payment_commits_before_ack_and_carries_the_producer_trace()
    {
        using var listener = new ActivityListener { ShouldListenTo = source => source.Name == "RideHailing.Messaging",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded };
        ActivitySource.AddActivityListener(listener);
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using (var setup = await connection.CreateChannelAsync()) await RabbitTopologyV1.DeclareAsync(setup);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var acknowledged = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var committed = false; var ackBeforeCommit = false; ActivityTraceId consumedTrace = default;
        var repo = new PaymentRepository(database.Source); var handler = new PaymentMessageHandler(repo);
        var trip = Guid.NewGuid(); var key = Guid.NewGuid().ToString();
        var message = new MessageEnvelopeV1<PaymentMessage>(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow,
            "flow", null, trip.ToString("D"), 1, new(trip, key, 1000, "USD"));
        var consumer = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", async (envelope, token) => {
            consumedTrace = Activity.Current!.TraceId; entered.SetResult(); await release.Task.WaitAsync(token);
            await handler.HandleAsync(envelope, token);
            committed = true;
        }, stop.Token, () => { ackBeforeCommit = !committed; acknowledged.TrySetResult(); });
        using var root = new Activity("trip-saga").SetIdFormat(ActivityIdFormat.W3C).Start();
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", message));
        await entered.Task.WaitAsync(stop.Token);
        Assert.False(acknowledged.Task.IsCompleted); Assert.Null(await repo.GetAsync(key, stop.Token));
        release.SetResult(); await acknowledged.Task.WaitAsync(stop.Token);
        Assert.False(ackBeforeCommit); Assert.NotNull(await repo.GetAsync(key, stop.Token));
        Assert.Equal(root.TraceId, consumedTrace);
        stop.Cancel(); await Assert.ThrowsAnyAsync<OperationCanceledException>(() => consumer);
    }

    [Fact]
    public async Task Interrupted_before_commit_is_redelivered_without_payment_effect()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(); await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var trip = Guid.NewGuid(); var key = Guid.NewGuid().ToString();
        var message = new MessageEnvelopeV1<PaymentMessage>(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow,
            "flow", null, trip.ToString("D"), 1, new(trip, key, 1000, "USD"));
        var consumer = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", async (_, token) => {
            entered.SetResult(); await Task.Delay(Timeout.Infinite, token);
        }, stop.Token);
        await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", message);
        await entered.Task.WaitAsync(stop.Token); stop.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => consumer);
        Assert.Null(await new PaymentRepository(database.Source).GetAsync(key, CancellationToken.None));
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        BasicGetResult? delivery;
        do { delivery = await channel.BasicGetAsync("payment.commands.v1", false, deadline.Token); if (delivery is null) await Task.Delay(25, deadline.Token); } while (delivery is null);
        Assert.True(delivery.Redelivered); Assert.Equal(message.MessageId.ToString("D"), delivery.BasicProperties.MessageId);
        await channel.BasicAckAsync(delivery.DeliveryTag, false);
    }
    [Theory]
    [InlineData("empty-key")]
    [InlineData("empty-trip")]
    [InlineData("bad-amount")]
    [InlineData("bad-currency")]
    [InlineData("wrong-aggregate")]
    [InlineData("missing-payload")]
    public async Task Invalid_command_is_permanent_even_when_database_is_unreachable(string fault)
    {
        await using var source = Npgsql.NpgsqlDataSource.Create("Host=127.0.0.1;Port=1;Database=unreachable;Username=test;Timeout=1");
        var trip = Guid.NewGuid();
        var payload = new PaymentMessage(trip, "key", 1000, "USD");
        payload = fault switch {
            "empty-key" => payload with { OperationKey = "" },
            "empty-trip" => payload with { TripId = Guid.Empty },
            "bad-amount" => payload with { AmountMinor = -1 },
            "bad-currency" => payload with { Currency = "bad-code" },
            "missing-payload" => null!, _ => payload
        };
        var message = new MessageEnvelopeV1<PaymentMessage>(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow,
            "flow", null, fault == "wrong-aggregate" ? "wrong" : trip.ToString("D"), 1, payload);
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() =>
            new PaymentMessageHandler(new PaymentRepository(source)).HandleAsync(message, CancellationToken.None));
        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
    }

    [Fact]
    public async Task Connection_loss_before_commit_is_observable_and_redelivers_original()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var connection = await factory.CreateConnectionAsync();
        await using (var channel = await connection.CreateChannelAsync()) await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var trip = Guid.NewGuid(); var key = Guid.NewGuid().ToString();
        var message = new MessageEnvelopeV1<PaymentMessage>(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow,
            "flow", null, trip.ToString("D"), 1, new(trip, key, 1000, "USD"));
        var run = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", async (_, token) => {
            entered.TrySetResult(); await Task.Delay(Timeout.Infinite, token);
        }, timeout.Token);
        await publisher.PublishAsync("", "payment.commands.v1", message);
        await entered.Task.WaitAsync(timeout.Token);
        await connection.CloseAsync();
        await Assert.ThrowsAsync<IOException>(() => run);
        Assert.Null(await new PaymentRepository(database.Source).GetAsync(key, timeout.Token));
        await using var recovered = await factory.CreateConnectionAsync();
        await using var reader = await recovered.CreateChannelAsync();
        BasicGetResult? delivery;
        do {
            delivery = await reader.BasicGetAsync("payment.commands.v1", false, timeout.Token);
            if (delivery is null) await Task.Delay(50, timeout.Token);
        } while (delivery is null);
        Assert.True(delivery.Redelivered);
        Assert.Equal(message.MessageId.ToString("D"), delivery.BasicProperties.MessageId);
        await reader.BasicAckAsync(delivery.DeliveryTag, false);
    }

}
