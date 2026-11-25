using System.Diagnostics;
using Dapper;
using Payment.Domain;
using Payment.Persistence;
using RideHailing.Messaging;
using RabbitMQ.Client;
using Testcontainers.RabbitMq;

namespace Payment.Tests;

public sealed class PaymentOutboxTests : IAsyncLifetime
{
    private readonly PaymentFixture database = new();
    public Task InitializeAsync() => database.InitializeAsync();
    public Task DisposeAsync() => database.DisposeAsync();
    private async Task Seed() => await new PaymentRepository(database.Source).ExecuteAsync("outbox", Guid.NewGuid(),
        PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);

    [Fact]
    public async Task Creation_trace_is_persisted_and_outbox_publish_is_reparented_to_it()
    {
        var captured = new List<Activity>();
        using var listener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == "RideHailing.Messaging",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity => { lock (captured) captured.Add(activity); }
        };
        ActivitySource.AddActivityListener(listener);

        ActivityTraceId creationTrace;
        using (var root = new Activity("payment.creation").SetIdFormat(ActivityIdFormat.W3C).Start())
        {
            creationTrace = root.TraceId;
            await new PaymentRepository(database.Source).ExecuteAsync("creation-trace", Guid.NewGuid(),
                PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        }

        await using (var c = await database.Source.OpenConnectionAsync())
        {
            var traceParent = await c.ExecuteScalarAsync<string>(
                "SELECT trace_parent FROM payment_events WHERE operation_id=(SELECT id FROM payment_operations WHERE operation_key='creation-trace')");
            Assert.NotNull(traceParent);
            Assert.True(ActivityContext.TryParse(traceParent, null, out var persisted));
            Assert.Equal(creationTrace, persisted.TraceId);
        }

        Assert.True(await new PaymentOutbox(database.Source).DispatchOneAsync(
            (_, _) => Task.FromResult(PublishOutcome.Confirmed), default));

        Assert.Contains(captured, activity =>
            activity.DisplayName == "payment.outbox" && activity.TraceId == creationTrace);
    }

    [Fact]
    public async Task Closed_publish_channel_is_observable_and_new_publisher_recovers_pending_event()
    {
        await Seed();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(); await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        Assert.True(publisher.IsOpen);
        // A missing exchange closes only the publishing channel, not the connection/consumer.
        await new PaymentOutbox(database.Source).DispatchOneAsync((m, ct) => publisher.PublishAsync("missing.fixture.exchange", "payment.authorized", m, ct), default);
        Assert.False(publisher.IsOpen); Assert.True(connection.IsOpen);
        await using var c = await database.Source.OpenConnectionAsync();
        Assert.Equal(0, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE sent_at IS NOT NULL"));
        await c.ExecuteAsync("UPDATE payment_events SET next_attempt_at=now()");
        await using var recovered = await ConfirmedPublisher.CreateAsync(connection);
        await new PaymentOutbox(database.Source).DispatchOneAsync((m, ct) => recovered.PublishAsync(RabbitTopologyV1.EventsExchange, "payment.authorized", m, ct), default);
        Assert.Equal(1, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE sent_at IS NOT NULL"));
    }

    [Theory]
    [InlineData(PublishOutcome.Unknown)]
    [InlineData(PublishOutcome.Unroutable)]
    [InlineData(PublishOutcome.Nacked)]
    public async Task Non_confirm_never_marks_sent_and_restart_reuses_identity(PublishOutcome outcome)
    {
        await Seed(); var ids = new List<Guid>();
        await new PaymentOutbox(database.Source).DispatchOneAsync((m, _) => { ids.Add(m.MessageId); return Task.FromResult(outcome); }, default);
        await using var c = await database.Source.OpenConnectionAsync();
        Assert.Equal(0, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE sent_at IS NOT NULL"));
        await c.ExecuteAsync("UPDATE payment_events SET next_attempt_at=now()");
        await new PaymentOutbox(database.Source).DispatchOneAsync((m, _) => { ids.Add(m.MessageId); return Task.FromResult(PublishOutcome.Confirmed); }, default);
        Assert.Equal(2, ids.Count); Assert.Equal(ids[0], ids[1]);
        Assert.Equal(1, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE sent_at IS NOT NULL"));
    }

    [Fact]
    public async Task Confirm_then_crash_rolls_back_sent_marker_and_republishes_same_id()
    {
        await Seed(); var ids = new List<Guid>();
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterConfirmBeforeMark, TimeSpan.FromSeconds(10));
        var first = new PaymentOutbox(database.Source).DispatchOneAsync((m, _) => {
            ids.Add(m.MessageId); return Task.FromResult(PublishOutcome.Confirmed);
        }, default, faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(5));
        barrier.Fail(); await Assert.ThrowsAsync<IOException>(() => first);
        await new PaymentOutbox(database.Source).DispatchOneAsync((m, _) => { ids.Add(m.MessageId); return Task.FromResult(PublishOutcome.Confirmed); }, default);
        Assert.Equal(2, ids.Count); Assert.Equal(ids[0], ids[1]);
    }

    [Fact]
    public async Task Concurrent_relays_skip_locked_event_and_publish_real_persistent_envelope()
    {
        await Seed();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build(); await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(); await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterConfirmBeforeMark, TimeSpan.FromSeconds(10));
        var first = new PaymentOutbox(database.Source).DispatchOneAsync((m, ct) => publisher.PublishAsync(RabbitTopologyV1.EventsExchange, "payment.authorized", m, ct), default, faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(await new PaymentOutbox(database.Source).DispatchOneAsync((_, _) => throw new Exception("Locked row published twice"), default));
        barrier.Continue(); Assert.True(await first);
        var delivered = await channel.BasicGetAsync("trip.payment.events.v1", false);
        Assert.NotNull(delivered); Assert.True(delivered.BasicProperties.Persistent);
        await channel.BasicAckAsync(delivered.DeliveryTag, false);
    }
}
