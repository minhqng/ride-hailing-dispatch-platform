using System.Diagnostics.Metrics;
using RideHailing.Messaging;
using RabbitMQ.Client;
using Testcontainers.RabbitMq;

namespace Messaging.Tests;

[Collection(IntegrationCollection.Name)]
public sealed class BrokerMetricsTests
{
    [Fact]
    public async Task Queue_depth_and_consumer_latency_are_observable_from_a_real_broker_path()
    {
        var depths = new List<(long Value, string? Queue)>();
        var consumerLatencies = new List<(double Value, string? Queue, string? Outcome)>();
        using var listener = new MeterListener
        {
            InstrumentPublished = (instrument, owner) =>
            {
                if (instrument.Meter.Name == MessagingMetrics.Meter.Name) owner.EnableMeasurementEvents(instrument);
            }
        };
        listener.SetMeasurementEventCallback<long>((instrument, value, tags, _) =>
        {
            if (instrument.Name != "broker_queue_depth") return;
            lock (depths)
                depths.Add((value, Tag(tags, "messaging.destination.name")));
        });
        listener.SetMeasurementEventCallback<double>((instrument, value, tags, _) =>
        {
            if (instrument.Name != "consumer_latency_ms") return;
            lock (consumerLatencies)
                consumerLatencies.Add((value,
                    Tag(tags, "messaging.destination.name"),
                    Tag(tags, "messaging.consumer.outcome")));
        });
        listener.Start();

        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory
            { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await channel.QueuePurgeAsync("payment.commands.v1");
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        var message = new MessageEnvelopeV1<object>(Guid.NewGuid(), "MetricsProbe", 1,
            DateTimeOffset.UtcNow, "flow", null, "trip", 1, new { });
        Assert.Equal(PublishOutcome.Confirmed,
            await publisher.PublishAsync("", "payment.commands.v1", message));

        MessagingMetrics.ClearQueueDepth();
        await using var probe = await BrokerQueueMetricsProbe.CreateAsync(connection, ["payment.commands.v1"]);
        await probe.SampleAsync();
        listener.RecordObservableInstruments();
        Assert.Contains(depths, item => item.Queue == "payment.commands.v1" && item.Value == 1);

        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var acknowledged = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var consumer = ManualAckConsumer.RunAsync<object>(connection, "payment.commands.v1",
            (_, _) => Task.CompletedTask, stop.Token, () => acknowledged.TrySetResult());
        await acknowledged.Task.WaitAsync(stop.Token);
        stop.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => consumer);

        Assert.Contains(consumerLatencies, item =>
            item.Queue == "payment.commands.v1" && item.Outcome == "ack" && item.Value >= 0);
        MessagingMetrics.ClearQueueDepth();
    }

    private static string? Tag(ReadOnlySpan<KeyValuePair<string, object?>> tags, string key)
    {
        foreach (var tag in tags)
            if (tag.Key == key) return tag.Value?.ToString();
        return null;
    }
}
