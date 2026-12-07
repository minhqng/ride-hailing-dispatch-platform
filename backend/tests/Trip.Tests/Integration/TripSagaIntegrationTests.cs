extern alias PaymentSvc;

using Npgsql;
using RabbitMQ.Client;
using Testcontainers.RabbitMq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

// A-W10 durable shared core (docs/05A §14, exit gate G1) on real PostgreSQL:
// Saga/cleanup/Outbox intents commit in the SAME transaction as Trip state;
// authoritative Payment results settle only registered operation keys;
// stale/duplicate facts are no-ops; restart/recovery reuses the same
// operation identities; a COMPLETED Trip is never regressed
// (point-of-no-return); release/void cleanup is exact and never faked.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripSagaIntegrationTests(TripPostgresFixture fixture)
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static readonly DateTime Now = new(2026, 10, 25, 0, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    // ---- wire helpers -----------------------------------------------------

    private static MessageEnvelopeV1<JsonElement> DriverMessage(string type,
        TripIntegrationFact fact, long version) => new(Guid.NewGuid(), type, 1,
        DateTimeOffset.UtcNow, "saga-flow", "saga-cause", fact.DriverId!, version,
        JsonSerializer.SerializeToElement(type == "DriverAccepted" ? fact with { OperationId = fact.OperationId ?? Guid.NewGuid() } : fact, Web));

    private static Guid PaymentMessageId(Guid operationId, string type)
    {
        var identity = SHA256.HashData(Encoding.UTF8.GetBytes($"{operationId:D}|{type}|1"));
        return new Guid(identity.AsSpan(0, 16));
    }

    // The exact C-side PaymentEventV1 wire shape (camelCase, deterministic id).
    private static MessageEnvelopeV1<JsonElement> PaymentMessage(string type, Guid tripId,
        Guid operationId, string operationKey, string status, long amountMinor = 10000,
        string currency = "VND", Guid? messageId = null) => new(
        messageId ?? PaymentMessageId(operationId, type), type, 1, DateTimeOffset.UtcNow,
        "saga-flow", "saga-cause", operationId.ToString("D"), null,
        JsonSerializer.SerializeToElement(new
        {
            messageId = messageId ?? PaymentMessageId(operationId, type),
            messageType = type,
            schemaVersion = 1,
            tripId,
            operationId,
            operationKey,
            paymentStatus = status,
            amountMinor,
            currency,
            occurredAt = DateTimeOffset.UtcNow
        }, Web));

    private static JsonElement PayloadOf(TripOutboxMessage message) =>
        JsonSerializer.Deserialize<JsonElement>(message.Payload, Web);

    private sealed record Lineage(string DriverId, Guid Reservation, int Round, string AuthKey);

    private sealed record Snapshot(Trip.Domain.Trip Trip, TripSaga? Saga, TripDbContext Db) : IAsyncDisposable
    {
        public ValueTask DisposeAsync() => Db.DisposeAsync();
    }

    // ---- seeds ------------------------------------------------------------

    private async Task<(Trip.Domain.Trip Trip, Lineage Lineage)> ReserveAndAcceptAsync(
        long amountMinor = 10000)
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-saga-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(amountMinor, "VND", "v1", Now), Now);
        await new TripRepository(db).AddAsync(trip);

        var lineage = new Lineage("driver-saga-" + Guid.NewGuid().ToString("N")[..8],
            Guid.NewGuid(), 0, TripWorkflow.OperationKey(trip.TripId, "authorize"));
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(DriverMessage("DriverReserved",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 1), default);
        await handler.HandleAsync(DriverMessage("DriverAccepted",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 2), default);
        // Reset the isolated saga deadline; recovery scenarios below overwrite it.
        await db.Sagas.Where(x => x.TripId == trip.TripId).ExecuteUpdateAsync(
            s => s.SetProperty(x => x.DeadlineAt, (DateTime?)Now.AddDays(1)));
        return (trip, lineage);
    }

    private async Task<(Trip.Domain.Trip Trip, Guid OperationId, Lineage Lineage)> AuthorizedUntilAsync(
        long amountMinor = 10000)
    {
        var (trip, lineage) = await ReserveAndAcceptAsync(amountMinor);
        var operationId = Guid.NewGuid();
        await new TripMessageHandler(Options).HandleAsync(PaymentMessage("PaymentAuthorized",
            trip.TripId, operationId, lineage.AuthKey, "AUTHORIZED", amountMinor), default);
        return (trip, operationId, lineage);
    }

    private async Task<Snapshot> SnapshotAsync(Guid tripId, int? sagaRound = null)
    {
        // Keep related Outbox/cleanup/receipt queries alive for the assertions
        // that use the returned snapshot; each caller disposes it with await using.
        var db = new TripDbContext(Options);
        var saga = sagaRound is { } round
            ? await db.Sagas.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == tripId && x.MatchingRound == round)
            : await db.Sagas.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == tripId);
        return new(TripMapper.ToDomain(await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId)),
            saga, db);
    }

    private async Task<List<TripCleanupIntent>> VoidIntentsAsync(TripDbContext db, Guid tripId) =>
        await db.CleanupIntents.Where(x => x.TripId == tripId && x.Kind == "VoidAuthorization").ToListAsync();

    private async Task<List<TripOutboxMessage>> OutboxAsync(TripDbContext db, Guid tripId, string type) =>
        await db.Outbox.Where(x => x.AggregateId == tripId && x.MessageType == type).ToListAsync();

    // Deterministic restart scan: only the target saga is overdue, whatever
    // wall-clock time the suite runs at.
    private async Task<int> MarkOnlyOverdueAsync(Guid tripId)
    {
        await using var tune = new TripDbContext(Options);
        await tune.Sagas.Where(x => x.TripId != tripId).ExecuteUpdateAsync(
            s => s.SetProperty(x => x.DeadlineAt, (DateTime?)Now.AddDays(30)));
        await tune.Sagas.Where(x => x.TripId == tripId).ExecuteUpdateAsync(
            s => s.SetProperty(x => x.DeadlineAt, (DateTime?)Now));
        return await new TripWorkflowRecovery(Options).MarkOverdueAsync(Now.AddMinutes(5));
    }

    // ---- tests ------------------------------------------------------------

    [Fact]
    public async Task Durable_authorization_roundtrips_through_real_payment_outbox_and_broker()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var schema = "payment_" + Guid.NewGuid().ToString("N");
        await using var tripDb = new TripDbContext(Options);
        await tripDb.Database.ExecuteSqlRawAsync($"CREATE SCHEMA {schema}");
        try
        {
            await using var source = NpgsqlDataSource.Create(new NpgsqlConnectionStringBuilder(fixture.ConnectionString)
                { SearchPath = schema }.ConnectionString);
            await using (var connection = await source.OpenConnectionAsync())
            {
                await using var setup = connection.CreateCommand();
                setup.CommandText = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql"));
                await setup.ExecuteNonQueryAsync();
            }
            var command = await tripDb.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "AuthorizePayment");
            var envelope = new MessageEnvelopeV1<JsonElement>(command.MessageId, command.MessageType,
                command.SchemaVersion, command.OccurredAt, command.CorrelationId, command.CausationId,
                command.AggregateId.ToString("D"), command.AggregateVersion, PayloadOf(command));
            await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
            await broker.StartAsync();
            await using var brokerConnection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
            await using var channel = await brokerConnection.CreateChannelAsync();
            await RabbitTopologyV1.DeclareAsync(channel);
            await using var publisher = await ConfirmedPublisher.CreateAsync(brokerConnection);
            Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(command.Exchange, command.RoutingKey, envelope, default));
            var delivery = await channel.BasicGetAsync("payment.commands.v1", false);
            Assert.NotNull(delivery);
            var paymentEnvelope = JsonSerializer.Deserialize<MessageEnvelopeV1<PaymentSvc::Payment.PaymentMessage>>(delivery.Body.Span, Web)!;
            var payment = new PaymentSvc::Payment.Persistence.PaymentRepository(source);
            var consumer = new PaymentSvc::Payment.PaymentMessageHandler(payment);
            await consumer.HandleAsync(paymentEnvelope, default);
            await consumer.HandleAsync(paymentEnvelope, default);
            await channel.BasicAckAsync(delivery.DeliveryTag, false);
            Assert.True(await new PaymentSvc::Payment.Persistence.PaymentOutbox(source).DispatchOneAsync(
                (message, ct) => publisher.PublishAsync(RabbitTopologyV1.EventsExchange, "payment.authorized", message, ct), default));
            var result = await channel.BasicGetAsync("trip.payment.events.v1", false);
            Assert.NotNull(result);
            Assert.True(result.BasicProperties.Persistent);
            var fact = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(result.Body.Span, Web)!;
            var handler = new TripMessageHandler(Options);
            await handler.HandleAsync(fact, default);
            await handler.HandleAsync(fact, default);
            await channel.BasicAckAsync(result.DeliveryTag, false);
            await using var saved = await SnapshotAsync(trip.TripId);
            Assert.Equal(TripState.ReadyToStart, saved.Trip.State);
            Assert.Equal(lineage.AuthKey, saved.Trip.PaymentOperationKey);
            Assert.Equal("SUCCEEDED", saved.Saga!.Status);
            Assert.Single(await saved.Db.MessageReceipts.Where(x => x.MessageId == fact.MessageId).ToListAsync());
            Assert.Equal(PaymentSvc::Payment.Domain.PaymentOperationState.Authorized, (await payment.GetAsync(lineage.AuthKey, default))!.State);
            await using var ledger = await source.OpenConnectionAsync();
            await using var count = ledger.CreateCommand();
            count.CommandText = "SELECT count(*) FROM payment_operations";
            Assert.Equal(1L, await count.ExecuteScalarAsync());
        }
        finally
        {
            await tripDb.Database.ExecuteSqlRawAsync($"DROP SCHEMA {schema} CASCADE");
        }
    }

    [Fact]
    public async Task Payment_result_before_acceptance_is_reconciled_from_durable_receipt()
    {
        var schema = "receipt_" + Guid.NewGuid().ToString("N");
        var isolated = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(fixture.ConnectionString) { SearchPath = schema }.ConnectionString).Options;
        await using var db = new TripDbContext(isolated);
        await db.Database.ExecuteSqlRawAsync($"CREATE SCHEMA {schema}");
        try
        {
            await db.Database.MigrateAsync();
            var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
                new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", Now), Now);
            await new TripRepository(db).AddAsync(trip);
            var handler = new TripMessageHandler(isolated);
            var payment = PaymentMessage("PaymentAuthorized", trip.TripId, Guid.NewGuid(),
                TripWorkflow.OperationKey(trip.TripId, "authorize"), "AUTHORIZED");
            await handler.HandleAsync(payment, default);
            Assert.Equal("PendingWorkflow", (await db.MessageReceipts.SingleAsync(x => x.MessageId == payment.MessageId)).Outcome);
            var reservation = Guid.NewGuid();
            await handler.HandleAsync(DriverMessage("DriverReserved", new(trip.TripId, 0, "early-payment-driver", reservation), 1), default);
            await handler.HandleAsync(DriverMessage("DriverAccepted", new(trip.TripId, 0, "early-payment-driver", reservation), 2), default);
            Assert.Equal(TripState.DriverAccepted, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
            await new TripWorkflowRecovery(isolated).ReconcileAsync();
            db.ChangeTracker.Clear();
            Assert.Equal(TripState.ReadyToStart, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
            Assert.Equal("Applied", (await db.MessageReceipts.SingleAsync(x => x.MessageId == payment.MessageId)).Outcome);
            await handler.HandleAsync(payment, default);
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId && x.MessageType == "AuthorizePayment").ToListAsync());
        }
        finally
        {
            await db.Database.ExecuteSqlRawAsync($"DROP SCHEMA {schema} CASCADE");
        }
    }

    [Fact]
    public async Task Acceptance_commits_saga_and_authorization_intent_atomically()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync(12000);
        await using var db = new TripDbContext(Options);
        var saved = TripMapper.ToDomain(await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == trip.TripId));
        Assert.Equal(TripState.DriverAccepted, saved.State);
        Assert.Equal(3, saved.Version);

        var saga = await db.Sagas.AsNoTracking().SingleAsync(x => x.TripId == trip.TripId);
        Assert.Equal(TripOutboxMessage.Identity(trip.TripId, "saga"), saga.SagaId);
        Assert.Equal("PAYMENT_AUTH_PENDING", saga.CurrentStep);
        Assert.Equal("PENDING", saga.Status);
        Assert.Equal(lineage.AuthKey, saga.PendingOperationKey);
        Assert.Equal(lineage.AuthKey, saga.AuthorizationKey);
        Assert.False(saga.CancelRequested);
        Assert.False(saga.AuthorizationResolved);
        Assert.Equal(lineage.DriverId, saga.DriverId);
        Assert.Equal(lineage.Reservation, saga.ReservationId);
        Assert.Equal(lineage.Round, saga.MatchingRound);

        var authorize = Assert.Single(await OutboxAsync(db, trip.TripId, "AuthorizePayment"));
        Assert.Equal(RabbitTopologyV1.CommandsExchange, authorize.Exchange);
        Assert.Equal("payment.AuthorizePayment", authorize.RoutingKey);
        var payload = PayloadOf(authorize);
        Assert.Equal(lineage.AuthKey, payload.GetProperty("operationKey").GetString());
        Assert.Equal(trip.TripId, payload.GetProperty("tripId").GetGuid());
        Assert.Equal(12000, payload.GetProperty("amountMinor").GetInt64());
        Assert.Equal("VND", payload.GetProperty("currency").GetString());
    }

    [Fact]
    public async Task Saga_transition_and_outbox_intent_rollback_together()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        await using var tx = await db.Database.BeginTransactionAsync();
        var repository = new TripRepository(db);
        var aggregate = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-rollback-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(10000, "VND", "v1", Now), Now);
        await repository.AddAsync(aggregate);
        Assert.True(aggregate.RecordDriverReservation("driver-rollback", Guid.NewGuid(), 0, Now));
        await repository.SaveAsync(aggregate);
        Assert.True(aggregate.RecordDriverAccepted(aggregate.AssignedDriverId!, aggregate.ReservationId!.Value, 0, Now));
        await repository.SaveAsync(aggregate);
        Assert.Equal(TripState.DriverAccepted, aggregate.State);
        Assert.Single(await OutboxAsync(db, aggregate.TripId, "AuthorizePayment"));
        Assert.Single(await db.Sagas.Where(x => x.TripId == aggregate.TripId).ToListAsync());
        await tx.RollbackAsync();

        await using var verify = new TripDbContext(Options);
        Assert.Empty(await verify.Outbox.Where(x => x.AggregateId == aggregate.TripId).ToListAsync());
        Assert.Empty(await verify.Sagas.Where(x => x.TripId == aggregate.TripId).ToListAsync());
    }

    [Fact]
    public async Task Authorization_success_prepares_pickup_and_duplicates_are_noops()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        const string type = "PaymentAuthorized";
        var operationId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage(type, trip.TripId, operationId, lineage.AuthKey, "AUTHORIZED"), default);

        await using var after = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.ReadyToStart, after.Trip.State);
        Assert.Equal(4, after.Trip.Version);
        Assert.True(after.Trip.IsPaymentAuthorized);
        Assert.Equal(lineage.AuthKey, after.Trip.PaymentOperationKey);
        Assert.Equal("READY_TO_START", after.Saga!.CurrentStep);
        Assert.Equal("SUCCEEDED", after.Saga.Status);
        Assert.True(after.Saga.AuthorizationResolved);
        Assert.True(after.Saga.AuthorizationSucceeded);
        Assert.Null(after.Saga.PendingOperationKey);
        Assert.Equal(operationId, after.Saga.AuthorizationOperationId);
        Assert.Single(await OutboxAsync(after.Db, trip.TripId, "AuthorizePayment"));

        // Same authoritative fact under a new transport id: no-op (no state,
        // no Version, no saga step, no extra intent).
        var duplicate = PaymentMessage(type, trip.TripId, operationId, lineage.AuthKey, "AUTHORIZED", messageId: Guid.NewGuid());
        await handler.HandleAsync(duplicate, default);
        await using var repeated = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.ReadyToStart, repeated.Trip.State);
        Assert.Equal(4, repeated.Trip.Version);
        Assert.Equal("SUCCEEDED", repeated.Saga!.Status);
        Assert.Equal(2, repeated.Saga.StepVersion);
        Assert.Single(await OutboxAsync(repeated.Db, trip.TripId, "AuthorizePayment"));
        var receipt = await repeated.Db.MessageReceipts.AsNoTracking()
            .SingleAsync(x => x.MessageId == duplicate.MessageId);
        Assert.Equal("StaleNoOp", receipt.Outcome);
    }

    [Fact]
    public async Task Authorization_failure_compensates_with_exact_release_and_no_void()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(PaymentMessage("PaymentAuthorizationFailed", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);

        await using var after = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.DriverAccepted, after.Trip.State); // release outcome still outstanding
        Assert.Equal(3, after.Trip.Version);
        Assert.Equal("COMPENSATING", after.Saga!.CurrentStep);
        Assert.Equal("COMPENSATING", after.Saga.Status);
        Assert.True(after.Saga.CancelRequested);
        Assert.True(after.Saga.AuthorizationResolved);
        Assert.False(after.Saga.AuthorizationSucceeded);
        var intent = Assert.Single(await after.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
        Assert.Equal("ReleaseReservation", intent.Kind);
        Assert.Equal(lineage.Reservation.ToString("D"), intent.Identity);
        Assert.Equal(lineage.DriverId, intent.DriverId);
        Assert.Equal(lineage.Round, intent.MatchingRound);
        Assert.Null(intent.ConfirmedAt);
        // DEC-W10-DRIVER-RELEASE: release is executed by the guarded HTTP
        // authority, so no unroutable driver.release command is generated.
        Assert.Empty(await OutboxAsync(after.Db, trip.TripId, "ReleaseDriver"));
        Assert.DoesNotContain(await after.Db.Outbox.Where(x => x.AggregateId == trip.TripId).ToListAsync(),
            x => x.RoutingKey == "driver.release");
        Assert.Empty(await VoidIntentsAsync(after.Db, trip.TripId));

        // Exact reservation evidence completes pre-start compensation.
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        await using var finished = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, finished.Trip.State);
        Assert.Equal(4, finished.Trip.Version);
        Assert.Equal("CANCELLED", finished.Saga!.CurrentStep);
        Assert.Equal("COMPENSATED", finished.Saga.Status);
        Assert.Empty(await VoidIntentsAsync(finished.Db, trip.TripId));

        // Redelivered release evidence changes nothing and is reported stale.
        var replay = DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3);
        await handler.HandleAsync(replay, default);
        await using var still = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, still.Trip.State);
        Assert.Equal(4, still.Trip.Version);
        Assert.Single(await still.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
        var receipt = await still.Db.MessageReceipts.AsNoTracking().SingleAsync(x => x.MessageId == replay.MessageId);
        Assert.Equal("StaleNoOp", receipt.Outcome);
    }

    [Fact]
    public async Task Release_confirmation_cannot_bypass_driver_source_version_fence()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(PaymentMessage("PaymentAuthorizationFailed", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);
        var stale = DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 2);
        await handler.HandleAsync(stale, default);
        await using (var pending = await SnapshotAsync(trip.TripId))
        {
            Assert.Equal(TripState.DriverAccepted, pending.Trip.State);
            Assert.Equal("COMPENSATING", pending.Saga!.Status);
            Assert.Null((await pending.Db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
            Assert.Equal("StaleNoOp", (await pending.Db.MessageReceipts.SingleAsync(x => x.MessageId == stale.MessageId)).Outcome);
        }
        await handler.HandleAsync(stale with { MessageId = Guid.NewGuid(), AggregateVersion = 3 }, default);
        await using var finished = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, finished.Trip.State);
        Assert.Equal("COMPENSATED", finished.Saga!.Status);
        Assert.NotNull((await finished.Db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
    }

    [Theory]
    [InlineData(null)]
    [InlineData(0L)]
    public async Task Release_confirmation_requires_positive_source_version(long? version)
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(PaymentMessage("PaymentAuthorizationFailed", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);
        var invalid = DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3) with { AggregateVersion = version };
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(invalid, default));
        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
        await using var pending = await SnapshotAsync(trip.TripId);
        Assert.Equal("COMPENSATING", pending.Saga!.Status);
        Assert.Null((await pending.Db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
        Assert.False(await pending.Db.MessageReceipts.AnyAsync(x => x.MessageId == invalid.MessageId));
    }

    [Fact]
    public async Task Stale_authorization_success_after_compensated_saga_conflicts()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(PaymentMessage("PaymentAuthorizationFailed", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        await using var finished = await SnapshotAsync(trip.TripId);
        Assert.Equal("COMPENSATED", finished.Saga!.Status);

        // A different operation id under a settled authorization key is a
        // contradictory fact: reconciled, never applied.
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(
            PaymentMessage("PaymentAuthorized", trip.TripId, Guid.NewGuid(), lineage.AuthKey, "AUTHORIZED"), default));
        Assert.Equal(FailureClass.DomainConflict, error.Failure);
        await using var again = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, again.Trip.State);
        Assert.Equal("COMPENSATED", again.Saga!.Status);
        Assert.Empty(await again.Db.CleanupIntents.Where(x => x.TripId == trip.TripId && x.ConfirmedAt == null).ToListAsync());
    }

    [Fact]
    public async Task Late_failed_authorization_releases_only_old_assignment_without_cancelling_current_assignment()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var replacementReservation = Guid.NewGuid();
        await using (var db = new TripDbContext(Options))
        {
            // Model a newer assignment winning while the old Payment result was
            // delayed. The Saga must keep its original cleanup lineage.
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE trips
                SET assigned_driver_id = {"driver-replacement"},
                    reservation_id = {replacementReservation},
                    matching_round = {lineage.Round + 1}
                WHERE trip_id = {trip.TripId}
                """);
        }

        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(PaymentMessage("PaymentAuthorizationFailed", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);
        await using var compensating = await SnapshotAsync(trip.TripId, lineage.Round);
        var oldRelease = Assert.Single(await compensating.Db.CleanupIntents
            .Where(x => x.TripId == trip.TripId && x.Kind == "ReleaseReservation").ToListAsync());
        Assert.Equal(lineage.Reservation.ToString("D"), oldRelease.Identity);
        Assert.Equal(lineage.DriverId, oldRelease.DriverId);
        Assert.Equal(lineage.Round, oldRelease.MatchingRound);

        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);

        await using var settled = await SnapshotAsync(trip.TripId, lineage.Round);
        Assert.Equal(TripState.DriverAccepted, settled.Trip.State);
        Assert.Equal("driver-replacement", settled.Trip.AssignedDriverId);
        Assert.Equal(replacementReservation, settled.Trip.ReservationId);
        Assert.Equal(lineage.Round + 1, settled.Trip.MatchingRound);
        Assert.Equal("COMPENSATED", settled.Saga!.Status);
    }

    [Fact]
    public async Task Rider_cancelled_during_authorization_voids_only_after_release_and_results()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var handler = new TripMessageHandler(Options);
        await using var accepted = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.DriverAccepted, accepted.Trip.State);
        Assert.Equal(CancelTripStatus.Cancelled,
            (await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, accepted.Trip.Version)).Status);

        await using var cancelled = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, cancelled.Trip.State);
        Assert.Equal(4, cancelled.Trip.Version);
        Assert.True(cancelled.Saga!.CancelRequested);
        Assert.Equal("COMPENSATING", cancelled.Saga.Status);
        var intent = Assert.Single(await cancelled.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
        Assert.Equal(lineage.Reservation.ToString("D"), intent.Identity);
        Assert.Null(intent.ConfirmedAt);
        Assert.Empty(await VoidIntentsAsync(cancelled.Db, trip.TripId));

        // Release alone cannot claim the authorization refund; payment says no:
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        await using var released = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, released.Trip.State);
        Assert.Equal("COMPENSATING", released.Saga!.Status);
        Assert.Empty(await VoidIntentsAsync(released.Db, trip.TripId));

        // The late authorization success requires the exact void.
        var operationId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage("PaymentAuthorized", trip.TripId, operationId, lineage.AuthKey, "AUTHORIZED"), default);
        await using var pendingVoid = await SnapshotAsync(trip.TripId);
        Assert.Equal("PAYMENT_VOID_PENDING", pendingVoid.Saga!.CurrentStep);
        Assert.Equal("COMPENSATING", pendingVoid.Saga.Status);
        var voidKey = Trip.Infrastructure.Execution.HttpPaymentVoidAuthority.DeriveVoidOperationKey(lineage.AuthKey);
        Assert.Equal(voidKey, pendingVoid.Saga.VoidKey);
        Assert.False(pendingVoid.Trip.IsPaymentAuthorized);
        var voidIntent = Assert.Single(await VoidIntentsAsync(pendingVoid.Db, trip.TripId));
        Assert.Equal(lineage.AuthKey, voidIntent.Identity);
        Assert.Null(voidIntent.ConfirmedAt);
        var voidCommand = Assert.Single(await OutboxAsync(pendingVoid.Db, trip.TripId, "VoidPayment"));
        Assert.Equal("payment.VoidPayment", voidCommand.RoutingKey);
        var voidPayload = PayloadOf(voidCommand);
        Assert.Equal(Trip.Infrastructure.Execution.HttpPaymentVoidAuthority.DeriveVoidOperationKey(lineage.AuthKey), voidPayload.GetProperty("operationKey").GetString());
        Assert.Equal(lineage.AuthKey, voidPayload.GetProperty("authorizationOperationKey").GetString());
        Assert.Empty(await OutboxAsync(pendingVoid.Db, trip.TripId, "ReleaseDriver"));

        // Exact authoritative void finishes compensation; duplicates stay no-ops.
        var voidId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage("PaymentVoided", trip.TripId, voidId, voidKey, "VOIDED"), default);
        await using var done = await SnapshotAsync(trip.TripId);
        Assert.Equal("CANCELLED", done.Saga!.CurrentStep);
        Assert.Equal("COMPENSATED", done.Saga.Status);
        Assert.Equal(voidId, done.Saga.VoidOperationId);
        Assert.NotNull((await VoidIntentsAsync(done.Db, trip.TripId)).Single(x => x.Identity == lineage.AuthKey).ConfirmedAt);

        await handler.HandleAsync(PaymentMessage("PaymentVoided", trip.TripId, voidId, voidKey, "VOIDED", messageId: Guid.NewGuid()), default);
        await using var repeated = await SnapshotAsync(trip.TripId);
        Assert.Equal("COMPENSATED", repeated.Saga!.Status);
        Assert.Equal(voidId, repeated.Saga.VoidOperationId);
        Assert.Single(await OutboxAsync(repeated.Db, trip.TripId, "VoidPayment"));
    }

    [Fact]
    public async Task Completed_trip_never_regresses_under_capture_events()
    {
        var (trip, _, lineage) = await AuthorizedUntilAsync();
        await using (var db = new TripDbContext(Options))
        {
            var repository = new TripRepository(db);
            var moving = (await repository.GetAsync(trip.TripId))!;
            Assert.True(moving.StartTrip(lineage.DriverId, lineage.Reservation, lineage.Round, Now.AddMinutes(1)));
            await repository.SaveAsync(moving);
            var completing = (await repository.GetAsync(trip.TripId))!;
            Assert.True(completing.CompleteTrip(lineage.DriverId, lineage.Reservation, lineage.Round, Now.AddMinutes(2)));
            await repository.SaveAsync(completing);
        }

        await using var paid = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, paid.Trip.State);
        Assert.Equal(6, paid.Trip.Version);
        var captureKey = TripWorkflow.OperationKey(trip.TripId, "capture");
        Assert.Equal("PAYMENT_CAPTURE_PENDING", paid.Saga!.CurrentStep);
        Assert.Equal("PENDING", paid.Saga.Status);
        Assert.Equal(captureKey, paid.Saga.CaptureKey);
        Assert.Equal(captureKey, paid.Saga.PendingOperationKey);
        var capture = Assert.Single(await OutboxAsync(paid.Db, trip.TripId, "CapturePayment"));
        var capturePayload = PayloadOf(capture);
        Assert.Equal(captureKey, capturePayload.GetProperty("operationKey").GetString());
        Assert.Equal(lineage.AuthKey, capturePayload.GetProperty("authorizationOperationKey").GetString());
        Assert.Single(await OutboxAsync(paid.Db, trip.TripId, "AuthorizePayment"));

        var handler = new TripMessageHandler(Options);
        var captureId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage("PaymentCapturePending", trip.TripId, captureId, captureKey, "CAPTURE_PENDING"), default);
        await using var pending = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, pending.Trip.State);
        Assert.Equal(6, pending.Trip.Version);
        Assert.Equal(captureId, pending.Saga!.CaptureOperationId);
        Assert.False(pending.Saga.CaptureResolved);

        await handler.HandleAsync(PaymentMessage("PaymentRequiresReview", trip.TripId, captureId, captureKey, "REQUIRES_REVIEW"), default);
        await using var review = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, review.Trip.State);
        Assert.Equal("REQUIRES_REVIEW", review.Saga!.Status);
        Assert.Equal("CAPTURE_REQUIRES_REVIEW", review.Saga.FailureCode);

        // Recovery already made the outcome visible: a repeated pending fact
        // must not regress the review or clear its failure code.
        await handler.HandleAsync(PaymentMessage("PaymentCapturePending", trip.TripId, captureId, captureKey, "CAPTURE_PENDING", messageId: Guid.NewGuid()), default);
        await using var guarded = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, guarded.Trip.State);
        Assert.Equal("REQUIRES_REVIEW", guarded.Saga!.Status);
        Assert.Equal("CAPTURE_REQUIRES_REVIEW", guarded.Saga.FailureCode);
        Assert.Single(await OutboxAsync(guarded.Db, trip.TripId, "CapturePayment"));

        // The late authoritative capture settles the operation; trip stays COMPLETED.
        await handler.HandleAsync(PaymentMessage("PaymentCaptured", trip.TripId, captureId, captureKey, "CAPTURED"), default);
        await using var captured = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, captured.Trip.State);
        Assert.Equal(6, captured.Trip.Version);
        Assert.Equal("COMPLETED", captured.Saga!.CurrentStep);
        Assert.Equal("SUCCEEDED", captured.Saga.Status);
        Assert.True(captured.Saga.CaptureResolved);
        Assert.Null(captured.Saga.PendingOperationKey);

        await handler.HandleAsync(PaymentMessage("PaymentCaptured", trip.TripId, captureId, captureKey, "CAPTURED", messageId: Guid.NewGuid()), default);
        await using var duplicated = await SnapshotAsync(trip.TripId);
        Assert.Equal("SUCCEEDED", duplicated.Saga!.Status);
        Assert.True(duplicated.Saga.CaptureResolved);
        Assert.Single(await OutboxAsync(duplicated.Db, trip.TripId, "CapturePayment"));
    }

    [Fact]
    public async Task Restart_reuses_operation_identity_and_overdue_review_settles_normally()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync(10000);
        // Deterministic recovery: only this trip's pending saga is overdue.
        await using var tune = new TripDbContext(Options);
        var authIntentId = (await OutboxAsync(tune, trip.TripId, "AuthorizePayment")).Single().MessageId;
        Assert.Equal(TripOutboxMessage.Identity(trip.TripId, lineage.AuthKey), authIntentId);
        Assert.Equal(1, await MarkOnlyOverdueAsync(trip.TripId));
        await using var overdueSnapshot = await SnapshotAsync(trip.TripId);
        var overdue = overdueSnapshot.Saga!;
        Assert.Equal("REQUIRES_REVIEW", overdue.Status);
        Assert.Equal("DEADLINE_OUTCOME_UNKNOWN", overdue.FailureCode);
        Assert.Null(overdue.DeadlineAt);
        Assert.Equal(lineage.AuthKey, overdue.PendingOperationKey);
        Assert.Equal(lineage.AuthKey, overdue.AuthorizationKey);

        // The same authorize identity may settle the review state; no new intent.
        var handler = new TripMessageHandler(Options);
        var operationId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage("PaymentAuthorized", trip.TripId, operationId, lineage.AuthKey, "AUTHORIZED"), default);
        await using var settled = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.ReadyToStart, settled.Trip.State);
        Assert.Equal("READY_TO_START", settled.Saga!.CurrentStep);
        Assert.Equal("SUCCEEDED", settled.Saga.Status);
        Assert.Equal(operationId, settled.Saga.AuthorizationOperationId);
        var authorize = await OutboxAsync(settled.Db, trip.TripId, "AuthorizePayment");
        Assert.Single(authorize);
        Assert.Equal(authIntentId, authorize.Single().MessageId);
        Assert.Empty(await settled.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
    }

    [Fact]
    public async Task Late_reserve_after_cancellation_is_durable_cleanup_with_backfilled_outbox()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-late-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(10000, "VND", "v1", Now), Now);
        await new TripRepository(db).AddAsync(trip);
        Assert.Equal(CancelTripStatus.Cancelled,
            (await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, trip.Version)).Status);

        // A pre-outbox cleanup obligation committed without a command row.
        var driverId = "driver-late-" + Guid.NewGuid().ToString("N")[..8];
        var reservation = Guid.NewGuid();
        db.CleanupIntents.Add(new TripCleanupIntent
        {
            TripId = trip.TripId, Kind = "ReleaseReservation", Identity = reservation.ToString("D"),
            DriverId = driverId, MatchingRound = 0, CreatedAt = Now
        });
        await db.SaveChangesAsync();
        Assert.Empty(await OutboxAsync(db, trip.TripId, "ReleaseDriver"));

        var handler = new TripMessageHandler(Options);
        var fact = new TripIntegrationFact(trip.TripId, 0, driverId, reservation);
        await handler.HandleAsync(DriverMessage("DriverReserved", fact, 1), default);
        await handler.HandleAsync(DriverMessage("DriverReserved", fact, 1), default);

        await using var verify = new TripDbContext(Options);
        var saved = (await new TripRepository(verify).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.Cancelled, saved.State);
        Assert.Equal(2, saved.Version);
        Assert.Null(saved.ReservationId);
        var intent = Assert.Single(await verify.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
        Assert.Equal(reservation.ToString("D"), intent.Identity);
        Assert.Null(intent.ConfirmedAt);
        Assert.Empty(await OutboxAsync(verify, trip.TripId, "ReleaseDriver"));
        Assert.Empty(await verify.Sagas.Where(x => x.TripId == trip.TripId).ToListAsync());
    }

    [Fact]
    public async Task Completed_while_authorization_unknown_forwards_to_same_stable_capture_on_late_success()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        var authKey = lineage.AuthKey;

        // Physical completion is truth while the authorization outcome is still
        // UNKNOWN. The public domain transition cannot express this combination,
        // so the durable state is written directly (as a recovered/legacy
        // completion would be) and then observed through the normal SaveAsync path.
        await using (var db = new TripDbContext(Options))
        {
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trips SET state = 'COMPLETED' WHERE trip_id = {trip.TripId}");
            var repository = new TripRepository(db);
            var completed = (await repository.GetAsync(trip.TripId))!;
            Assert.Equal(TripState.Completed, completed.State);
            await repository.SaveAsync(completed);
        }

        await using var unknown = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, unknown.Trip.State);
        Assert.Equal("PAYMENT_CAPTURE_PENDING", unknown.Saga!.CurrentStep);
        Assert.Equal("REQUIRES_REVIEW", unknown.Saga.Status);
        Assert.Equal("AUTHORIZATION_OUTCOME_UNKNOWN", unknown.Saga.FailureCode);
        Assert.Equal(authKey, unknown.Saga.PendingOperationKey);
        Assert.Null(unknown.Saga.CaptureKey);
        Assert.False(unknown.Saga.AuthorizationResolved);
        Assert.Empty(await OutboxAsync(unknown.Db, trip.TripId, "CapturePayment"));

        // The matching late authorization success issues the one stable capture
        // key in the same transaction as the Saga transition and Outbox intent.
        var operationId = Guid.NewGuid();
        await new TripMessageHandler(Options).HandleAsync(
            PaymentMessage("PaymentAuthorized", trip.TripId, operationId, authKey, "AUTHORIZED"), default);

        var captureKey = TripWorkflow.OperationKey(trip.TripId, "capture");
        await using var captured = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, captured.Trip.State);
        Assert.False(captured.Trip.IsPaymentAuthorized); // no second truth on physical Trip
        Assert.True(captured.Saga!.AuthorizationResolved);
        Assert.True(captured.Saga.AuthorizationSucceeded);
        Assert.Equal(operationId, captured.Saga.AuthorizationOperationId);
        Assert.Equal(captureKey, captured.Saga.CaptureKey);
        Assert.Equal("PAYMENT_CAPTURE_PENDING", captured.Saga.CurrentStep);
        Assert.Equal("PENDING", captured.Saga.Status);
        Assert.Equal(captureKey, captured.Saga.PendingOperationKey);
        Assert.Null(captured.Saga.FailureCode);
        var capture = Assert.Single(await OutboxAsync(captured.Db, trip.TripId, "CapturePayment"));
        var payload = PayloadOf(capture);
        Assert.Equal(captureKey, payload.GetProperty("operationKey").GetString());
        Assert.Equal(authKey, payload.GetProperty("authorizationOperationKey").GetString());
        // The intent was created by this exact payment transaction, not a retry.
        Assert.Equal(PaymentMessageId(operationId, "PaymentAuthorized").ToString("D"), capture.CausationId);
        Assert.Single(await OutboxAsync(captured.Db, trip.TripId, "AuthorizePayment"));

        // Crash/replay of the payment result reuses the same key and never
        // creates a second capture command or regresses the step.
        await new TripMessageHandler(Options).HandleAsync(PaymentMessage("PaymentAuthorized",
            trip.TripId, operationId, authKey, "AUTHORIZED", messageId: Guid.NewGuid()), default);
        await using var replay = await SnapshotAsync(trip.TripId);
        Assert.Equal(captureKey, replay.Saga!.CaptureKey);
        Assert.Equal("PAYMENT_CAPTURE_PENDING", replay.Saga.CurrentStep);
        Assert.Single(await OutboxAsync(replay.Db, trip.TripId, "CapturePayment"));
        Assert.Single(await OutboxAsync(replay.Db, trip.TripId, "AuthorizePayment"));
    }

    [Fact]
    public async Task Completed_while_authorization_unknown_late_failure_stays_completed_in_review()
    {
        var (trip, lineage) = await ReserveAndAcceptAsync();
        await using (var db = new TripDbContext(Options))
        {
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trips SET state = 'COMPLETED' WHERE trip_id = {trip.TripId}");
            var repository = new TripRepository(db);
            await repository.SaveAsync((await repository.GetAsync(trip.TripId))!);
        }

        await new TripMessageHandler(Options).HandleAsync(PaymentMessage("PaymentAuthorizationFailed",
            trip.TripId, Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);

        await using var after = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Completed, after.Trip.State);
        Assert.Equal("PAYMENT_CAPTURE_PENDING", after.Saga!.CurrentStep);
        Assert.Equal("REQUIRES_REVIEW", after.Saga.Status);
        Assert.Equal("AUTHORIZATION_FAILED_BUT_TRIP_COMPLETED", after.Saga.FailureCode);
        Assert.Equal(lineage.AuthKey, after.Saga.PendingOperationKey);
        Assert.Null(after.Saga.CaptureKey);
        Assert.Empty(await OutboxAsync(after.Db, trip.TripId, "CapturePayment"));
        Assert.Empty(await after.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
    }

    [Fact]
    public async Task Cancellation_cleanup_survives_replay_and_restart_without_duplicate_commands()
    {
        var (trip, _, lineage) = await AuthorizedUntilAsync();
        await using var beforeCancel = await SnapshotAsync(trip.TripId);
        var version = beforeCancel.Trip.Version;
        Assert.Equal(CancelTripStatus.Cancelled,
            (await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, version)).Status);

        await using var cancelled = await SnapshotAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, cancelled.Trip.State);
        Assert.Equal("COMPENSATING", cancelled.Saga!.Status);
        Assert.Empty(await OutboxAsync(cancelled.Db, trip.TripId, "ReleaseDriver"));
        Assert.Single(await cancelled.Db.CleanupIntents.Where(
            x => x.TripId == trip.TripId && x.Kind == "ReleaseReservation").ToListAsync());
        Assert.Empty(await VoidIntentsAsync(cancelled.Db, trip.TripId));

        // Lost-response replay of the same rider command must not duplicate the
        // durable release obligation or produce an obsolete release command.
        Assert.Equal(CancelTripStatus.Cancelled,
            (await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, version)).Status);
        await using var replayed = await SnapshotAsync(trip.TripId);
        Assert.Empty(await OutboxAsync(replayed.Db, trip.TripId, "ReleaseDriver"));
        Assert.Single(await replayed.Db.CleanupIntents.Where(
            x => x.TripId == trip.TripId && x.Kind == "ReleaseReservation").ToListAsync());

        // A fresh process settles the exact release and must create exactly one
        // deterministic void command.
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var voidKey = Trip.Infrastructure.Execution.HttpPaymentVoidAuthority.DeriveVoidOperationKey(lineage.AuthKey);
        await using var released = await SnapshotAsync(trip.TripId);
        Assert.Equal("PAYMENT_VOID_PENDING", released.Saga!.CurrentStep);
        Assert.Equal(voidKey, released.Saga.VoidKey);
        Assert.Single(await OutboxAsync(released.Db, trip.TripId, "VoidPayment"));
        Assert.Single(await VoidIntentsAsync(released.Db, trip.TripId));

        // Redelivered release evidence (new transport id) is a no-op repair.
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        await using var stable = await SnapshotAsync(trip.TripId);
        Assert.Equal(voidKey, stable.Saga!.VoidKey);
        Assert.Empty(await OutboxAsync(stable.Db, trip.TripId, "ReleaseDriver"));
        Assert.Single(await OutboxAsync(stable.Db, trip.TripId, "VoidPayment"));

        // Restart with the compensation overdue: review stays observable and the
        // late authoritative void still settles with the SAME void identity.
        Assert.Equal(1, await MarkOnlyOverdueAsync(trip.TripId));
        await using var overdue = await SnapshotAsync(trip.TripId);
        Assert.Equal("REQUIRES_REVIEW", overdue.Saga!.Status);
        Assert.Equal(voidKey, overdue.Saga.VoidKey);

        var voidId = Guid.NewGuid();
        await handler.HandleAsync(PaymentMessage("PaymentVoided", trip.TripId, voidId, voidKey, "VOIDED"), default);
        await using var done = await SnapshotAsync(trip.TripId);
        Assert.Equal("CANCELLED", done.Saga!.CurrentStep);
        Assert.Equal("COMPENSATED", done.Saga.Status);
        Assert.Equal(voidId, done.Saga.VoidOperationId);
        Assert.All(await done.Db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync(),
            x => Assert.NotNull(x.ConfirmedAt));

        // Redelivered void result never duplicates or regresses the terminal Saga.
        await handler.HandleAsync(PaymentMessage("PaymentVoided", trip.TripId, voidId, voidKey,
            "VOIDED", messageId: Guid.NewGuid()), default);
        await using var repeated = await SnapshotAsync(trip.TripId);
        Assert.Equal("COMPENSATED", repeated.Saga!.Status);
        Assert.Equal(voidId, repeated.Saga.VoidOperationId);
        Assert.Single(await OutboxAsync(repeated.Db, trip.TripId, "VoidPayment"));
        Assert.Empty(await OutboxAsync(repeated.Db, trip.TripId, "ReleaseDriver"));
    }

    // Payment facts must match the immutable fare before they change the saga.
    [Fact]
    public async Task Payment_event_with_tampered_amount_is_permanently_rejected_without_saga_mutation()
    {
        var schema = "tampered_" + Guid.NewGuid().ToString("N");
        var isolated = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(fixture.ConnectionString) { SearchPath = schema }.ConnectionString).Options;
        await using var db = new TripDbContext(isolated);
        await db.Database.ExecuteSqlRawAsync($"CREATE SCHEMA {schema}");
        try
        {
            await db.Database.MigrateAsync();
            var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
                new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", Now), Now);
            await new TripRepository(db).AddAsync(trip);
            var handler = new TripMessageHandler(isolated);
            // Establish the payment saga with the frozen fare via the normal
            // assignment facts, so the payment guard has live lineage to check.
            var reservation = Guid.NewGuid();
            await handler.HandleAsync(DriverMessage("DriverReserved",
                new(trip.TripId, 0, "tamper-proof-driver", reservation), 1), default);
            await handler.HandleAsync(DriverMessage("DriverAccepted",
                new(trip.TripId, 0, "tamper-proof-driver", reservation), 2), default);
            db.ChangeTracker.Clear();
            Assert.NotNull(await db.Sagas.SingleOrDefaultAsync(x => x.TripId == trip.TripId));

            var tampered = PaymentMessage("PaymentAuthorized", trip.TripId, Guid.NewGuid(),
                TripWorkflow.OperationKey(trip.TripId, "authorize"), "AUTHORIZED", amountMinor: 99_999);

            var ex = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(tampered, default));
            Assert.Equal(FailureClass.PermanentSchema, ex.Failure);

            db.ChangeTracker.Clear();
            var saga = await db.Sagas.SingleAsync(x => x.TripId == trip.TripId);
            Assert.False(saga.AuthorizationResolved);
            Assert.Equal(TripState.DriverAccepted, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
        }
        finally
        {
            await db.Database.ExecuteSqlRawAsync($"DROP SCHEMA {schema} CASCADE");
        }
    }
}
