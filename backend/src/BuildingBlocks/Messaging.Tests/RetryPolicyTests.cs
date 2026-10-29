using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;

namespace Messaging.Tests;

public sealed class RetryPolicyTests
{
    [Theory]
    [InlineData(FailureClass.TransientDependency, 1, FailureAction.Retry)]
    [InlineData(FailureClass.TransientDependency, 3, FailureAction.DeadLetter)]
    [InlineData(FailureClass.PermanentSchema, 1, FailureAction.DeadLetter)]
    [InlineData(FailureClass.DomainConflict, 1, FailureAction.Reject)]
    [InlineData(FailureClass.Duplicate, 1, FailureAction.Acknowledge)]
    [InlineData(FailureClass.UnknownSideEffect, 1, FailureAction.Reconcile)]
    [InlineData(FailureClass.AuthOrConfiguration, 1, FailureAction.DeadLetter)]
    public void Failure_classes_have_one_explicit_owner(FailureClass failure, int attempt, FailureAction action) =>
        Assert.Equal(action, RetryPolicy.Default.Decide(failure, attempt));

    [Fact]
    public async Task Poison_is_parked_once_and_healthy_message_is_not_starved()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        await using var router = await FailureRouter.CreateAsync(connection);
        var queue = "payment.commands.v1";
        await channel.BasicPublishAsync("", queue, true, new BasicProperties { Persistent = true, MessageId = "poison" }, new byte[] { 1 });
        await channel.BasicPublishAsync("", queue, true, new BasicProperties { Persistent = true, MessageId = "healthy" }, new byte[] { 2 });
        var bad = await GetAsync(channel, queue);
        var now = DateTimeOffset.UtcNow;
        var action = await router.TransferAsync(queue, bad.Body, bad.BasicProperties,
            new("poison", "Unsupported", 99, "flow", 1, FailureClass.PermanentSchema, now, now));
        Assert.Equal(FailureAction.DeadLetter, action);
        await channel.BasicAckAsync(bad.DeliveryTag, false);
        var good = await GetAsync(channel, queue); Assert.Equal("healthy", good.BasicProperties.MessageId);
        await channel.BasicAckAsync(good.DeliveryTag, false);
        var parked = await GetAsync(channel, queue + ".dead"); Assert.Equal("poison", parked.BasicProperties.MessageId);
        Assert.Equal(1, FailureRouter.Attempt(parked.BasicProperties));
        await channel.BasicAckAsync(parked.DeliveryTag, false);
        Assert.Null(await channel.BasicGetAsync(queue, false));
    }

    [Fact]
    public async Task Transient_delivery_has_finite_delayed_attempts()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel); await using var router = await FailureRouter.CreateAsync(connection);
        const string queue = "payment.commands.v1";
        await channel.BasicPublishAsync("", queue, true, new BasicProperties { Persistent = true, MessageId = "retry" }, new byte[] { 1 });
        for (var attempt = 1; attempt <= 3; attempt++)
        {
            var delivery = await GetAsync(channel, queue); Assert.Equal(attempt, FailureRouter.Attempt(delivery.BasicProperties));
            var now = DateTimeOffset.UtcNow;
            var action = await router.TransferAsync(queue, delivery.Body, delivery.BasicProperties,
                new("retry", "AuthorizePayment", 1, "flow", attempt, FailureClass.TransientDependency, now, now));
            Assert.Equal(attempt < 3 ? FailureAction.Retry : FailureAction.DeadLetter, action);
            await channel.BasicAckAsync(delivery.DeliveryTag, false);
        }
        var dead = await GetAsync(channel, queue + ".dead"); Assert.Equal(3, FailureRouter.Attempt(dead.BasicProperties));
    }


    [Fact]
    public async Task Expired_critical_retry_survives_temporarily_missing_destination()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management")
            // Only this fault fixture accelerates the broker's default 3-minute
            // dead-letter confirm retry interval; retention semantics are unchanged.
            .WithEnvironment("RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS",
                "-rabbit dead_letter_worker_publisher_confirm_timeout 1000")
            .Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        const string queue = "payment.commands.v1";
        await channel.QueueDeleteAsync(queue, false, false);
        await channel.BasicPublishAsync("", queue + ".retry", true,
            new BasicProperties { Persistent = true, MessageId = "retained-retry", Headers = new Dictionary<string, object?> { ["rh-attempt"] = 2 } }, new byte[] { 7 });
        // Force TTL expiry while there is no queue to accept the dead-letter.
        await Task.Delay(RetryPolicy.Default.DelayMilliseconds + 2000);
        await RabbitTopologyV1.DeclareAsync(channel);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(45));
        BasicGetResult? delivery;
        do {
            delivery = await channel.BasicGetAsync(queue, false, timeout.Token);
            if (delivery is null) await Task.Delay(100, timeout.Token);
        } while (delivery is null);
        Assert.Equal("retained-retry", delivery.BasicProperties.MessageId);
        Assert.Equal(2, FailureRouter.Attempt(delivery.BasicProperties));
        Assert.Equal(new byte[] { 7 }, delivery.Body.ToArray());
        await channel.BasicAckAsync(delivery.DeliveryTag, false);
    }


    [Theory]
    [InlineData(null)]
    [InlineData("original-transport-id")]
    public async Task Error_transfer_preserves_transport_identity_and_separate_diagnostic_id(string? transportId)
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await using var router = await FailureRouter.CreateAsync(connection);
        var diagnosticId = Guid.NewGuid().ToString("D");
        var now = DateTimeOffset.UtcNow;
        var reason = new string('r', 63) + "\U0001F600tail";
        await router.TransferAsync("payment.commands.v1", new byte[] { 1 },
            new BasicProperties { MessageId = transportId },
            new(diagnosticId, "Malformed", 1, "flow", 1, FailureClass.PermanentSchema, now, now, reason));
        var parked = await GetAsync(channel, "payment.commands.v1.dead");
        Assert.Equal(transportId, parked.BasicProperties.MessageId);
        Assert.Equal(diagnosticId, System.Text.Encoding.UTF8.GetString((byte[])parked.BasicProperties.Headers!["rh-message-id"]!));
        // Bounded at 64 chars; the emoji starting at index 63 would be split,
        // so the whole surrogate pair is dropped.
        Assert.Equal(new string('r', 63),
            System.Text.Encoding.UTF8.GetString((byte[])parked.BasicProperties.Headers!["rh-failure-reason"]!));
        await channel.BasicAckAsync(parked.DeliveryTag, false);

        // No reason means no diagnostic header at all.
        await router.TransferAsync("payment.commands.v1", new byte[] { 2 },
            new BasicProperties { MessageId = "no-reason" },
            new(diagnosticId, "Malformed", 1, "flow", 1, FailureClass.PermanentSchema, now, now));
        var bare = await GetAsync(channel, "payment.commands.v1.dead");
        Assert.Equal("no-reason", bare.BasicProperties.MessageId);
        Assert.False(bare.BasicProperties.Headers?.ContainsKey("rh-failure-reason") ?? false);
        await channel.BasicAckAsync(bare.DeliveryTag, false);
    }

    internal static async Task<BasicGetResult> GetAsync(IChannel channel, string queue)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        while (true)
        {
            var result = await channel.BasicGetAsync(queue, false, timeout.Token);
            if (result is not null) return result;
            await Task.Delay(50, timeout.Token);
        }
    }
}
