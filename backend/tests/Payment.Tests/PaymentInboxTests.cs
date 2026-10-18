using Dapper;
using Payment.Persistence;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;

namespace Payment.Tests;

public sealed class PaymentInboxTests(PaymentFixture database) : IClassFixture<PaymentFixture>
{
    private static MessageEnvelopeV1<PaymentMessage> Message() {
        var trip = Guid.NewGuid();
        return new(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow, "flow", null,
            trip.ToString("D"), 1, new(trip, Guid.NewGuid().ToString(), 1000, "USD"));
    }

    [Fact]
    public async Task Named_post_effect_fault_loses_response_but_same_key_reconcile_survives()
    {
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterPaymentEffect, TimeSpan.FromSeconds(10));
        var message = Message();
        var handling = new PaymentMessageHandler(new(database.Source, faults)).HandleAsync(message, default);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(5)); barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => handling);
        await new PaymentMessageHandler(new(database.Source)).HandleAsync(message, default);
        Assert.Equal("AUTHORIZED", (await new PaymentRepository(database.Source).ReconcileAsync(message.Payload.OperationKey)).Outcome);
        Assert.Equal(1, (await new PaymentRepository(database.Source).GetAsync(message.Payload.OperationKey, default))!.AttemptCount);
    }

    [Fact]
    public async Task Concurrent_duplicate_and_changed_content_have_one_atomic_effect()
    {
        var handler = new PaymentMessageHandler(new(database.Source));
        var message = Message();
        await Task.WhenAll(Enumerable.Range(0, 20).Select(_ => handler.HandleAsync(message, default)));
        await handler.HandleAsync(message with { CorrelationId = "new-trace" }, default);
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(
            message with { Payload = message.Payload with { AmountMinor = 2000 } }, default));
        Assert.Equal(FailureClass.DomainConflict, error.Failure);
        await using var c = await database.Source.OpenConnectionAsync();
        Assert.Equal(1, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM processed_messages WHERE message_id=@id", new { id = message.MessageId }));
        Assert.Equal(1, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE payload->>'operationKey'=@key", new { key = message.Payload.OperationKey }));
        Assert.Equal(1, (await new PaymentRepository(database.Source).GetAsync(message.Payload.OperationKey, default))!.AttemptCount);
    }

    [Fact]
    public async Task Receipt_failure_rolls_back_operation_and_result()
    {
        var message = Message();
        await using var c = await database.Source.OpenConnectionAsync();
        // Per-id constraint isolates this fault from other concurrently running tests.
        var name = "reject_" + Guid.NewGuid().ToString("N");
        await c.ExecuteAsync($"ALTER TABLE processed_messages ADD CONSTRAINT {name} CHECK (message_id <> '{message.MessageId:D}'::uuid)");
        try {
            await Assert.ThrowsAnyAsync<Exception>(() => new PaymentMessageHandler(new(database.Source)).HandleAsync(message, default));
            Assert.Null(await new PaymentRepository(database.Source).GetAsync(message.Payload.OperationKey, default));
            Assert.Equal(0, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE payload->>'operationKey'=@key", new { key = message.Payload.OperationKey }));
        } finally { await c.ExecuteAsync($"ALTER TABLE processed_messages DROP CONSTRAINT {name}"); }
        await new PaymentMessageHandler(new(database.Source)).HandleAsync(message, default);
    }

    [Fact]
    public async Task Commit_before_ack_failure_and_duplicate_publication_have_one_effect()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var connection = await factory.CreateConnectionAsync();
        await using (var channel = await connection.CreateChannelAsync()) await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(45));
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterCommitBeforeAck, TimeSpan.FromSeconds(30));
        var message = Message();
        var handler = new PaymentMessageHandler(new(database.Source));
        var first = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", handler.HandleAsync, stop.Token, faults: faults);
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", message, stop.Token));
        await barrier.Reached.WaitAsync(stop.Token);
        Assert.NotNull(await new PaymentRepository(database.Source).GetAsync(message.Payload.OperationKey, stop.Token));
        barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => first);
        // A producer that did not observe its first confirm republishes the SAME id.
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", message, stop.Token));
        var acknowledgements = 0;
        var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var restarted = ManualAckConsumer.RunAsync<PaymentMessage>(connection, "payment.commands.v1", handler.HandleAsync, stop.Token,
            () => { if (Interlocked.Increment(ref acknowledgements) == 2) done.TrySetResult(); });
        await done.Task.WaitAsync(stop.Token);
        stop.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => restarted);
        await using var c = await database.Source.OpenConnectionAsync();
        Assert.Equal(1, await c.ExecuteScalarAsync<int>("SELECT count(*) FROM processed_messages WHERE message_id=@id", new { id = message.MessageId }));
        Assert.Equal(1, (await new PaymentRepository(database.Source).GetAsync(message.Payload.OperationKey, default))!.AttemptCount);
    }
}
