using RideHailing.Messaging;

namespace Messaging.Tests;

/// <summary>
/// W14 static half of the quorum profile: no Docker is needed to prove the
/// declaration intent. The HA probe proves the same queue behaves as a quorum
/// queue when three real broker nodes run.
/// </summary>
public sealed class RabbitTopologyContractTests
{
    [Fact]
    public void Every_critical_queue_requests_quorum_and_retains_dead_letters()
    {
        var critical = RabbitTopologyV1.Queues.Where(queue => queue.Critical).ToArray();
        Assert.NotEmpty(critical);
        Assert.All(critical, queue =>
        {
            var dead = queue.Name + ".dead";
            var arguments = RabbitTopologyV1.DeadLetterArguments(queue, dead);

            Assert.Equal("quorum", arguments["x-queue-type"]);
            Assert.Equal("", arguments["x-dead-letter-exchange"]);
            Assert.Equal(dead, arguments["x-dead-letter-routing-key"]);
            Assert.Equal("at-least-once", arguments["x-dead-letter-strategy"]);
            Assert.Equal("reject-publish", arguments["x-overflow"]);

            var retry = RabbitTopologyV1.DeadLetterArguments(queue, queue.Name, RetryPolicy.Default.DelayMilliseconds);
            Assert.Equal("quorum", retry["x-queue-type"]);
            Assert.Equal(queue.Name, retry["x-dead-letter-routing-key"]);
            Assert.Equal(RetryPolicy.Default.DelayMilliseconds, retry["x-message-ttl"]);
            Assert.Equal("at-least-once", retry["x-dead-letter-strategy"]);
            Assert.Equal("reject-publish", retry["x-overflow"]);
        });
    }

    [Fact]
    public void Non_critical_notification_queues_remain_classic_signals()
    {
        var signals = RabbitTopologyV1.Queues.Where(queue => !queue.Critical).ToArray();
        Assert.NotEmpty(signals);
        Assert.All(signals, queue =>
        {
            var arguments = RabbitTopologyV1.DeadLetterArguments(queue, queue.Name + ".dead");
            Assert.Equal("classic", arguments["x-queue-type"]);
            Assert.DoesNotContain("x-dead-letter-strategy", arguments.Keys);
            Assert.DoesNotContain("x-overflow", arguments.Keys);
        });
    }

    [Fact]
    public void Critical_queue_set_matches_the_accepted_final_topology()
    {
        Assert.Equal(
        [
            "matching.cancellation.v1",
            "matching.commands.v1",
            "matching.intake.v1",
            "payment.commands.v1",
            "trip.driver.events.v1",
            "trip.matching.events.v1",
            "trip.payment.events.v1"
        ], RabbitTopologyV1.Queues.Where(queue => queue.Critical).Select(queue => queue.Name).Order().ToArray());

        Assert.Equal(
        [
            "notification.commands.v1",
            "notification.events.v1"
        ], RabbitTopologyV1.Queues.Where(queue => !queue.Critical).Select(queue => queue.Name).Order().ToArray());
    }

    [Fact]
    public void Queue_names_and_bindings_are_unique_and_use_versioned_exchanges()
    {
        Assert.Equal(RabbitTopologyV1.Queues.Count, RabbitTopologyV1.Queues.Select(queue => queue.Name).Distinct().Count());
        Assert.All(RabbitTopologyV1.Queues, queue =>
        {
            Assert.Contains(queue.Exchange, new[] { RabbitTopologyV1.EventsExchange, RabbitTopologyV1.CommandsExchange });
            Assert.False(string.IsNullOrWhiteSpace(queue.RoutingKey));
        });
    }
}
