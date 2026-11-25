using System.Diagnostics;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using RabbitMQ.Client;

namespace Messaging.Tests;

[Collection(IntegrationCollection.Name)]
public sealed class MessagingContractTests
{
    [Fact]
    public void Envelope_accepts_v1_business_lineage()
    {
        var envelope = new MessageEnvelopeV1<object>(
            Guid.NewGuid(), "TripUpdated", 1, DateTimeOffset.UtcNow,
            "flow-123", null, "trip-456", 3, new { state = "DRIVER_ACCEPTED" });

        envelope.Validate();
    }

    [Fact]
    public void Envelope_serializes_frozen_camel_case_contract()
    {
        var envelope = new MessageEnvelopeV1<object>(Guid.NewGuid(), "TripUpdated", 1,
            DateTimeOffset.UtcNow, "correlation", null, "trip", 1, new { });
        using var json = System.Text.Json.JsonDocument.Parse(System.Text.Json.JsonSerializer.Serialize(envelope));
        Assert.Equal("TripUpdated", json.RootElement.GetProperty("messageType").GetString());
        Assert.False(json.RootElement.TryGetProperty("MessageId", out _));
    }

    [Theory]
    [InlineData(0, "TripUpdated", "flow", "trip")]
    [InlineData(1, " ", "flow", "trip")]
    [InlineData(1, "TripUpdated", " ", "trip")]
    [InlineData(1, "TripUpdated", "flow", " ")]
    public void Envelope_rejects_missing_or_unsupported_identity(
        int version, string messageType, string correlationId, string aggregateId)
    {
        var envelope = new MessageEnvelopeV1<object>(
            Guid.NewGuid(), messageType, version, DateTimeOffset.UtcNow,
            correlationId, null, aggregateId, null, new { });

        Assert.ThrowsAny<ArgumentException>(envelope.Validate);
    }

    [Fact]
    public void Trace_context_round_trips_through_transport_headers()
    {
        Activity.DefaultIdFormat = ActivityIdFormat.W3C;
        Activity.ForceDefaultIdFormat = true;
        using var activity = new Activity("publish").SetIdFormat(ActivityIdFormat.W3C).Start();

        var headers = TraceContextHeaders.Capture(activity);
        var extracted = TraceContextHeaders.Extract(headers.ToDictionary(
            pair => pair.Key, pair => (string?)pair.Value));

        Assert.Equal(activity.TraceId, extracted.TraceId);
        Assert.Equal(activity.SpanId, extracted.SpanId);
        Assert.Equal(activity.ActivityTraceFlags, extracted.TraceFlags);
    }

    [Fact]
    public void Queue_family_names_exactly_the_owned_root_and_failure_destinations()
    {
        var family = RabbitTopologyV1.QueueFamily("payment.commands.v1");
        Assert.Equal(new[] { "payment.commands.v1", "payment.commands.v1.retry",
            "payment.commands.v1.dead", "payment.commands.v1.reconcile", "payment.commands.v1.rejected" }, family);
        Assert.All(family, queue => Assert.Contains(queue, RabbitTopologyV1.AllQueueNames));
        Assert.Throws<ArgumentException>(() => RabbitTopologyV1.QueueFamily("foreign.queue"));
    }

    [Fact]
    public void Rabbit_topology_is_versioned_durable_and_topic_based()
    {
        Assert.Equal("v1", RabbitTopologyV1.Version);
        Assert.Equal(2, RabbitTopologyV1.Exchanges.Count);
        Assert.All(RabbitTopologyV1.Exchanges, exchange =>
        {
            Assert.Equal("topic", exchange.Type);
            Assert.True(exchange.Durable);
        });
    }

    [Fact]
    public async Task Rabbit_topology_declaration_is_idempotent_on_real_broker()
    {
        await using var rabbit = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await rabbit.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(rabbit.GetConnectionString()) };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();

        await RabbitTopologyV1.DeclareAsync(channel);
        await RabbitTopologyV1.DeclareAsync(channel);

        await channel.ExchangeDeclarePassiveAsync(RabbitTopologyV1.EventsExchange);
        foreach (var queue in RabbitTopologyV1.Queues)
        {
            await channel.QueueDeclarePassiveAsync(queue.Name);
            await channel.QueueDeclarePassiveAsync(queue.Name + ".retry");
            await channel.QueueDeclarePassiveAsync(queue.Name + ".dead");
            await channel.BasicPublishAsync(queue.Exchange,
                queue.RoutingKey.Replace("#", "test"), new byte[] { 1 });
            // Broker routing is asynchronous, especially for quorum queues.
            // Wait for observable delivery with a bounded deadline, then assert it.
            BasicGetResult? delivery = null;
            for (var attempt = 0; attempt < 50 && delivery is null; attempt++)
            {
                delivery = await channel.BasicGetAsync(queue.Name, autoAck: false);
                if (delivery is null) await Task.Delay(100);
            }
            Assert.NotNull(delivery);
            Assert.Equal(new byte[] { 1 }, delivery.Body.ToArray());
            await channel.BasicRejectAsync(delivery.DeliveryTag, requeue: false);
            BasicGetResult? dead = null;
            for (var attempt = 0; attempt < 50 && dead is null; attempt++)
            {
                dead = await channel.BasicGetAsync(queue.Name + ".dead", autoAck: true);
                if (dead is null) await Task.Delay(100);
            }
            Assert.NotNull(dead);
        }
    }
}
