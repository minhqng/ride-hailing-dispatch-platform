using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using System.Text.Json;

namespace Messaging.Tests;

public sealed class MessagingRuntimeTests
{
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
        await channel.QueueDeleteAsync("payment.commands.v1.dead", false, false);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "Poison", 99, DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var run = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1", (_, _) => Task.CompletedTask, timeout.Token);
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

}
