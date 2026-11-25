using System.Diagnostics;
using RideHailing.Messaging;
using RabbitMQ.Client;
using Testcontainers.RabbitMq;

namespace Messaging.Tests;

public sealed class TelemetrySecrecyTests
{
    [Fact]
    public void Trace_transport_headers_never_carry_baggage_or_business_values()
    {
        using var activity = new Activity("pickup.verify").SetIdFormat(ActivityIdFormat.W3C).Start();
        activity.SetTag("pickup.pin", "4821");
        activity.AddBaggage("pickupPin", "4821");
        activity.AddBaggage("tripId", Guid.NewGuid().ToString("D"));

        var headers = TraceContextHeaders.Capture(activity);

        Assert.Equal(new[] { TraceContextHeaders.TraceParent }, headers.Keys.ToArray());
        Assert.DoesNotContain("4821", string.Join('|', headers.Values));
        Assert.DoesNotContain("pickup", string.Join('|', headers.Keys), StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task Failure_reason_scrubs_pin_like_numbers_before_broker_headers()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory
            { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await using var router = await FailureRouter.CreateAsync(connection);
        var now = DateTimeOffset.UtcNow;

        await router.TransferAsync("payment.commands.v1", new byte[] { 1 },
            new BasicProperties { MessageId = Guid.NewGuid().ToString("D") },
            new(Guid.NewGuid().ToString("D"), "Malformed", 1, "flow", 1, FailureClass.PermanentSchema,
                now, now, "handler rejected pickup pin 4821 for challenge 123456"));

        var parked = await RetryPolicyTests.GetAsync(channel, "payment.commands.v1.dead");
        var reason = System.Text.Encoding.UTF8.GetString(
            (byte[])parked.BasicProperties.Headers!["rh-failure-reason"]!);
        Assert.DoesNotContain("4821", reason);
        Assert.DoesNotContain("123456", reason);
        Assert.Contains("[REDACTED]", reason);
        await channel.BasicAckAsync(parked.DeliveryTag, false);
    }
}
