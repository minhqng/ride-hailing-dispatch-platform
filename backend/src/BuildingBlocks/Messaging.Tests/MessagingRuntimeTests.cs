using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using System.Text.Json;

namespace Messaging.Tests;

public sealed class MessagingRuntimeTests
{
    [Fact]
    public async Task Ordinary_and_replacement_ride_requested_keys_route_to_distinct_queues()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory
        {
            Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false
        }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        const string intake = "matching.intake.v1";
        const string replacement = "matching.commands.v1";
        await channel.QueuePurgeAsync(intake);
        await channel.QueuePurgeAsync(replacement);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);

        var ordinary = new MessageEnvelopeV1<object>(Guid.NewGuid(), "RideRequested", 1,
            DateTimeOffset.UtcNow, "flow", "cause", "trip", 1, new { });
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(
            RabbitTopologyV1.CommandsExchange, "ride.requested", ordinary));
        await AssertMessageCountAsync(channel, intake, 1);
        Assert.Equal(0u, (await channel.QueueDeclarePassiveAsync(replacement)).MessageCount);

        var replacementMessage = new MessageEnvelopeV1<object>(Guid.NewGuid(), "RideRequested", 1,
            DateTimeOffset.UtcNow, "flow", "cause", "trip", 2, new { });
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(
            RabbitTopologyV1.CommandsExchange, "matching.ride-requested", replacementMessage));
        await AssertMessageCountAsync(channel, replacement, 1);
        Assert.Equal(1u, (await channel.QueueDeclarePassiveAsync(intake)).MessageCount);
    }

    private static async Task AssertMessageCountAsync(IChannel channel, string queue, uint expected)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        while (true)
        {
            var count = (await channel.QueueDeclarePassiveAsync(queue, timeout.Token)).MessageCount;
            if (count == expected) return;
            Assert.True(count < expected, $"Queue {queue} exceeded expected count {expected} (observed {count}).");
            await Task.Delay(50, timeout.Token);
        }
    }

    [Fact]
    public async Task Publisher_distinguishes_confirm_unroutable_nack_and_connection_loss()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await channel.QueueDeclareAsync("bounded", true, false, false, new Dictionary<string, object?> {
            ["x-queue-type"] = "quorum", ["x-max-length"] = 1, ["x-overflow"] = "reject-publish" });
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Test", 1, DateTimeOffset.UtcNow, "flow", null, "aggregate", 1, new { });
        Assert.Equal(PublishOutcome.Unroutable, await publisher.PublishAsync("", "missing", message));
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync("", "bounded", message));
        // Quorum length-limit enforcement may overshoot by a small number of
        // messages while its replicated log applies the limit. Require a NACK
        // within a bounded number of confirmed writes, not on the exact second write.
        var overflow = PublishOutcome.Confirmed;
        for (var attempt = 0; attempt < 20 && overflow == PublishOutcome.Confirmed; attempt++)
        {
            overflow = await publisher.PublishAsync("", "bounded", message);
            if (overflow == PublishOutcome.Confirmed) await Task.Delay(50);
        }
        Assert.Equal(PublishOutcome.Nacked, overflow);
        await connection.CloseAsync();
        Assert.Equal(PublishOutcome.Unknown, await publisher.PublishAsync("", "bounded", message));
    }

    [Fact]
    public async Task Failed_error_transfer_does_not_ack_original()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Poison", 99, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => Task.CompletedTask, timeout.Token);
        // Startup declares the failure destinations. Inject the outage only
        // after subscription so startup cannot recreate the missing queue.
        while ((await channel.QueueDeclarePassiveAsync("payment.commands.v1", timeout.Token)).ConsumerCount == 0)
            await Task.Delay(25, timeout.Token);
        await channel.QueueDeleteAsync("payment.commands.v1.dead", false, false, timeout.Token);
        await channel.BasicPublishAsync("", "payment.commands.v1", true,
            new BasicProperties { Persistent = true, MessageId = message.MessageId.ToString("D") }, JsonSerializer.SerializeToUtf8Bytes(message));
        await Assert.ThrowsAnyAsync<Exception>(() => run);
        Assert.False(timeout.IsCancellationRequested);
        var delivery = await RetryPolicyTests.GetAsync(channel, "payment.commands.v1");
        Assert.True(delivery.Redelivered);
        Assert.Equal(message.MessageId.ToString("D"), delivery.BasicProperties.MessageId);
        await channel.BasicAckAsync(delivery.DeliveryTag, false);
    }

    [Fact]
    public async Task Broker_consumer_cancellation_is_visible_to_host()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => Task.CompletedTask, timeout.Token);
        while ((await channel.QueueDeclarePassiveAsync("payment.commands.v1", timeout.Token)).ConsumerCount == 0)
            await Task.Delay(25, timeout.Token);
        await channel.QueueDeleteAsync("payment.commands.v1", false, false);
        await Assert.ThrowsAsync<IOException>(() => run);
    }
    [Fact]
    public async Task Failure_after_ack_does_not_schedule_another_business_attempt()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var calls = 0;
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => {
            Interlocked.Increment(ref calls); return Task.CompletedTask;
        }, timeout.Token, () => throw new InvalidOperationException("Observer failed after ACK."));
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Test", 1, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync("", "payment.commands.v1", message));
        await Assert.ThrowsAsync<InvalidOperationException>(() => run);
        Assert.Equal(1, calls);
        foreach (var suffix in new[] { "", ".retry", ".dead", ".reconcile", ".rejected" })
            Assert.Equal(0u, (await channel.QueueDeclarePassiveAsync("payment.commands.v1" + suffix, timeout.Token)).MessageCount);
    }

    [Theory]
    [InlineData(FailureClass.PermanentSchema, ".dead", 1)]
    [InlineData(FailureClass.TransientDependency, ".dead", 3)]
    [InlineData(FailureClass.DomainConflict, ".rejected", 1)]
    [InlineData(FailureClass.UnknownSideEffect, ".reconcile", 1)]
    [InlineData(FailureClass.AuthOrConfiguration, ".dead", 1)]
    public async Task Real_consumer_routes_failures_without_starving_healthy_work(
        FailureClass failure, string suffix, int expectedAttempts)
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        const string queue = "payment.commands.v1";
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(40));
        var healthy = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var badId = Guid.NewGuid();
        var bad = new MessageEnvelopeV1<object>(badId, "Poison", 1, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { value = 1 });
        var body = JsonSerializer.SerializeToUtf8Bytes(bad);
        var calls = 0;
        var run = ManualAckConsumer.RunAsync<object>(connection, queue, (message, _) => {
            if (message.MessageId == badId) { Interlocked.Increment(ref calls); throw new MessageHandlingException(failure); }
            healthy.TrySetResult(); return Task.CompletedTask;
        }, timeout.Token);
        var first = DateTimeOffset.UtcNow.AddMinutes(-1);
        await channel.BasicPublishAsync("", queue, true,
            new BasicProperties { Persistent = true, MessageId = badId.ToString("D"), Headers = new Dictionary<string, object?> {
                ["rh-first-failure"] = first.ToString("O"), ["private-header"] = "must-not-transfer" } }, body);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        await publisher.PublishAsync("", queue, bad with { MessageId = Guid.NewGuid(), MessageType = "Healthy" });
        await healthy.Task.WaitAsync(timeout.Token);
        var parked = await RetryPolicyTests.GetAsync(channel, queue + suffix);
        Assert.Equal(expectedAttempts, calls);
        Assert.Equal(expectedAttempts, FailureRouter.Attempt(parked.BasicProperties));
        Assert.Equal(badId.ToString("D"), parked.BasicProperties.MessageId);
        Assert.Equal("Poison", parked.BasicProperties.Type);
        Assert.Equal("flow", parked.BasicProperties.CorrelationId);
        Assert.Equal(body, parked.Body.ToArray());
        var headers = parked.BasicProperties.Headers!;
        Assert.False(headers.ContainsKey("private-header"));
        Assert.Equal(failure.ToString(), System.Text.Encoding.UTF8.GetString((byte[])headers["rh-failure-class"]!));
        Assert.Equal(first.ToString("O"), System.Text.Encoding.UTF8.GetString((byte[])headers["rh-first-failure"]!));
        Assert.True(headers.ContainsKey("rh-last-failure"));
        await channel.BasicAckAsync(parked.DeliveryTag, false);
        timeout.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
    }

    [Fact]
    public async Task Unsupported_wire_version_never_enters_handler()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var calls = 0;
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => {
            Interlocked.Increment(ref calls); return Task.CompletedTask;
        }, timeout.Token);
        var bad = new MessageEnvelopeV1<object>(Guid.NewGuid(), "UnknownVersion", 99, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        await channel.BasicPublishAsync("", "payment.commands.v1", true,
            new BasicProperties { Persistent = true, MessageId = bad.MessageId.ToString("D") }, JsonSerializer.SerializeToUtf8Bytes(bad));
        var parked = await RetryPolicyTests.GetAsync(channel, "payment.commands.v1.dead");
        Assert.Equal(0, calls);
        Assert.Equal(1, FailureRouter.Attempt(parked.BasicProperties));
        Assert.Equal(99, parked.BasicProperties.Headers!["rh-schema-version"]);
        timeout.Cancel(); await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("not-a-uuid")]
    [InlineData("00000000-0000-0000-0000-000000000001")]
    public async Task Invalid_transport_identity_stays_invalid_after_parking_and_redrive(string? transportId)
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(25));
        var calls = 0;
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => {
            Interlocked.Increment(ref calls); return Task.CompletedTask;
        }, timeout.Token);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Command", 1, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        var body = JsonSerializer.SerializeToUtf8Bytes(message);
        var properties = new BasicProperties { Persistent = true, MessageId = transportId };
        await channel.BasicPublishAsync("", "payment.commands.v1", true, properties, body);
        for (var attempt = 0; attempt < 2; attempt++)
        {
            var parked = await RetryPolicyTests.GetAsync(channel, "payment.commands.v1.dead");
            Assert.Equal(transportId, parked.BasicProperties.MessageId);
            Assert.Equal(body, parked.Body.ToArray());
            Assert.Equal(0, calls);
            if (attempt == 0)
            {
                // Explicit single-message test redrive must not silently repair identity.
                await channel.BasicPublishAsync("", "payment.commands.v1", true,
                    new BasicProperties { Persistent = true, MessageId = parked.BasicProperties.MessageId,
                        Headers = parked.BasicProperties.Headers?.ToDictionary(x => x.Key, x => x.Value) }, parked.Body);
            }
            await channel.BasicAckAsync(parked.DeliveryTag, false);
        }
        timeout.Cancel(); await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
    }

    [Fact]
    public async Task Failure_timestamps_describe_failure_not_delivery_start()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        await RabbitTopologyV1.DeclareAsync(channel);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var failedAt = DateTimeOffset.MinValue;
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", async (_, token) => {
            await Task.Delay(100, token);
            failedAt = DateTimeOffset.UtcNow;
            throw new MessageHandlingException(FailureClass.UnknownSideEffect);
        }, timeout.Token);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Command", 1, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        await channel.BasicPublishAsync("", "payment.commands.v1", true,
            new BasicProperties { Persistent = true, MessageId = message.MessageId.ToString("D"),
                Headers = new Dictionary<string, object?> { ["rh-first-failure"] = DateTimeOffset.UtcNow.AddDays(1).ToString("O") } },
            JsonSerializer.SerializeToUtf8Bytes(message));
        var parked = await RetryPolicyTests.GetAsync(channel, "payment.commands.v1.reconcile");
        var headers = parked.BasicProperties.Headers!;
        var first = DateTimeOffset.Parse(System.Text.Encoding.UTF8.GetString((byte[])headers["rh-first-failure"]!), System.Globalization.CultureInfo.InvariantCulture);
        var last = DateTimeOffset.Parse(System.Text.Encoding.UTF8.GetString((byte[])headers["rh-last-failure"]!), System.Globalization.CultureInfo.InvariantCulture);
        Assert.True(first >= failedAt);
        Assert.True(last >= first);
        Assert.True(last <= DateTimeOffset.UtcNow);
        timeout.Cancel(); await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
    }

}
