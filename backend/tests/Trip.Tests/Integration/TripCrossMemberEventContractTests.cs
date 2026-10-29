using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;

namespace Trip.Tests.Integration;

// W09 B -> Trip production contract. Envelope shapes are copied from the real
// B-W09 producers, not from Trip's proposed DTO:
//   MatchingFailed (Matching outbox): messageId = resultIdentity,
//     aggregateId = tripId, aggregateVersion = workflowVersion,
//     payload { tripId, matchingRound, resultIdentity, workflowVersion }.
//   DriverReservationReleased (Driver outbox): messageId = intent id,
//     aggregateId = driverId, aggregateVersion = Driver aggregate version,
//     payload { driverId, tripId, reservationId, matchingRound, releaseReason }.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripCrossMemberEventContractTests(TripPostgresFixture fixture)
{
    private DbContextOptions<TripDbContext> Options(params IInterceptor[] interceptors) =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(fixture.ConnectionString)
            .AddInterceptors(interceptors).Options;

    private async Task<(Guid TripId, string RiderId)> SeedAsync()
    {
        await using var db = new TripDbContext(Options());
        await db.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "contract-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", now), now);
        await new TripRepository(db).AddAsync(trip);
        return (trip.TripId, trip.RiderId);
    }

    private static MessageEnvelopeV1<JsonElement> MatchingFailed(Guid tripId, int round,
        Guid? messageId = null, Guid? resultIdentity = null, long workflowVersion = 1, long? envelopeVersion = null)
    {
        var id = messageId ?? Guid.NewGuid();
        // MatchingOutbox persists System.Text.Json default (PascalCase) payload names.
        var payload = new
        {
            TripId = tripId,
            MatchingRound = round,
            ResultIdentity = resultIdentity ?? id,
            WorkflowVersion = workflowVersion
        };
        return new(id, "MatchingFailed", 1, DateTimeOffset.UtcNow, "flow-matching", "cause-matching",
            tripId.ToString("D"), envelopeVersion ?? workflowVersion, JsonSerializer.SerializeToElement(payload));
    }

    private static MessageEnvelopeV1<JsonElement> DriverFact(string type, Guid tripId, int round,
        string driverId, Guid reservationId, long driverVersion, Guid? messageId = null)
    {
        var payload = new
        {
            driverId,
            tripId,
            reservationId,
            matchingRound = round,
            releaseReason = type == "DriverReservationReleased" ? "rejected" : null
        };
        return new(messageId ?? Guid.NewGuid(), type, 1, DateTimeOffset.UtcNow, "flow-driver", "cause-driver",
            driverId, driverVersion, JsonSerializer.SerializeToElement(payload));
    }

    [Fact]
    public async Task MatchingFailed_current_round_terminalizes_once_and_replay_is_harmless()
    {
        var (tripId, _) = await SeedAsync();
        var handler = new TripMessageHandler(Options());
        var message = MatchingFailed(tripId, 0);

        await handler.HandleAsync(message, default);
        await handler.HandleAsync(message, default);
        // A new transport identity for the same terminal round is still harmless.
        await handler.HandleAsync(MatchingFailed(tripId, 0), default);

        await using var db = new TripDbContext(Options());
        var saved = (await new TripRepository(db).GetAsync(tripId))!;
        Assert.Equal(TripState.MatchFailed, saved.State);
        Assert.Equal(2, saved.Version);
        var receipts = await db.MessageReceipts.Where(x => x.TripId == tripId).ToListAsync();
        Assert.Equal(2, receipts.Count);
        Assert.Contains(receipts, x => x.Outcome == "Applied");
        Assert.Contains(receipts, x => x.Outcome == "StaleNoOp");
        var receipt = receipts.Single(x => x.Outcome == "Applied");
        Assert.Equal("MatchingFailed", receipt.MessageType);
        Assert.Equal(tripId.ToString("D"), receipt.SourceAggregateId);
        Assert.Equal(1, receipt.SourceVersion);
    }

    [Fact]
    public async Task MatchingFailed_from_an_older_round_cannot_change_a_newer_trip_round()
    {
        var (tripId, _) = await SeedAsync();
        await using (var db = new TripDbContext(Options()))
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trips SET matching_round = 1 WHERE trip_id = {tripId}");
        var handler = new TripMessageHandler(Options());

        await handler.HandleAsync(MatchingFailed(tripId, 0), default);

        await using (var db = new TripDbContext(Options()))
        {
            var saved = (await new TripRepository(db).GetAsync(tripId))!;
            Assert.Equal(TripState.Matching, saved.State);
            Assert.Equal(1, saved.Version);
            var receipt = Assert.Single(await db.MessageReceipts.Where(x => x.TripId == tripId).ToListAsync());
            Assert.Equal("StaleNoOp", receipt.Outcome);
        }

        // The current round still has authority to terminate the Trip.
        await handler.HandleAsync(MatchingFailed(tripId, 1), default);
        await using (var db = new TripDbContext(Options()))
            Assert.Equal(TripState.MatchFailed, (await new TripRepository(db).GetAsync(tripId))!.State);
    }

    [Fact]
    public async Task MatchingFailed_cannot_regress_a_reserved_assignment()
    {
        var (tripId, _) = await SeedAsync();
        var handler = new TripMessageHandler(Options());
        var reservation = Guid.NewGuid();

        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 0, "driver-a", reservation, 2), default);
        await handler.HandleAsync(MatchingFailed(tripId, 0), default);

        await using var db = new TripDbContext(Options());
        var saved = (await new TripRepository(db).GetAsync(tripId))!;
        Assert.Equal(TripState.DriverReserved, saved.State);
        Assert.Equal(2, saved.Version);
        Assert.Equal(reservation, saved.ReservationId);
        var failure = await db.MessageReceipts.SingleAsync(x => x.TripId == tripId && x.MessageType == "MatchingFailed");
        Assert.Equal("StateConflict", failure.Outcome);
    }

    [Fact]
    public async Task MatchingFailed_after_a_terminal_trip_is_a_no_op()
    {
        var (tripId, riderId) = await SeedAsync();
        await new CancelTripHandler(Options()).HandleAsync(tripId, riderId, 1);

        await new TripMessageHandler(Options()).HandleAsync(MatchingFailed(tripId, 0), default);

        await using var db = new TripDbContext(Options());
        var saved = (await new TripRepository(db).GetAsync(tripId))!;
        Assert.Equal(TripState.Cancelled, saved.State);
        Assert.Equal(2, saved.Version);
        var receipt = await db.MessageReceipts.SingleAsync(x => x.TripId == tripId && x.MessageType == "MatchingFailed");
        Assert.Equal("StaleNoOp", receipt.Outcome);
    }

    [Fact]
    public async Task DriverReservationReleased_current_reservation_returns_to_matching()
    {
        var (tripId, _) = await SeedAsync();
        var handler = new TripMessageHandler(Options());
        var reservation = Guid.NewGuid();

        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 0, "driver-a", reservation, 2), default);
        await handler.HandleAsync(
            DriverFact("DriverReservationReleased", tripId, 0, "driver-a", reservation, 3), default);

        await using var db = new TripDbContext(Options());
        var saved = (await new TripRepository(db).GetAsync(tripId))!;
        Assert.Equal(TripState.Matching, saved.State);
        Assert.Null(saved.ReservationId);
        Assert.Equal(3, saved.Version);
        var release = await db.MessageReceipts.SingleAsync(x =>
            x.TripId == tripId && x.MessageType == "DriverReservationReleased");
        Assert.Equal("Applied", release.Outcome);
    }

    [Fact]
    public async Task DriverReservationReleased_cannot_clear_a_newer_assignment()
    {
        var (tripId, _) = await SeedAsync();
        var handler = new TripMessageHandler(Options());
        var oldReservation = Guid.NewGuid();
        var newerReservation = Guid.NewGuid();

        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 0, "driver-a", oldReservation, 2), default);
        var firstRelease = DriverFact("DriverReservationReleased", tripId, 0, "driver-a", oldReservation, 3);
        await handler.HandleAsync(firstRelease, default);
        // The conclusive pre-acceptance release opened canonical round 1.
        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 1, "driver-b", newerReservation, 1), default);

        // Exact duplicate of the historical release: dedup must not touch B.
        await handler.HandleAsync(firstRelease, default);
        // A new transport id carrying a newer Driver revision still references
        // reservation A in the superseded round, so it cannot clear B.
        await handler.HandleAsync(
            DriverFact("DriverReservationReleased", tripId, 0, "driver-a", oldReservation, 5), default);

        var orphanReservation = Guid.NewGuid();
        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 0, "driver-c", orphanReservation, 2), default);
        await using (var db = new TripDbContext(Options()))
        {
            var saved = (await new TripRepository(db).GetAsync(tripId))!;
            Assert.Equal(TripState.DriverReserved, saved.State);
            Assert.Equal(newerReservation, saved.ReservationId);
            Assert.Equal("driver-b", saved.AssignedDriverId);
            Assert.Equal(4, saved.Version);
            var orphan = await db.CleanupIntents.SingleAsync(x => x.TripId == tripId &&
                x.Kind == "ReleaseReservation" && x.Identity == orphanReservation.ToString("D"));
            Assert.Equal("driver-c", orphan.DriverId);
            Assert.Equal(0, orphan.MatchingRound);
            await new CancelTripHandler(Options()).HandleAsync(tripId, saved.RiderId, saved.Version);
        }

        await handler.HandleAsync(
            DriverFact("DriverReservationReleased", tripId, 1, "driver-b", newerReservation, 6), default);
        await using var terminal = new TripDbContext(Options());
        var final = (await new TripRepository(terminal).GetAsync(tripId))!;
        Assert.Equal(TripState.Cancelled, final.State);
        Assert.Equal(newerReservation, final.ReservationId);
    }

    [Fact]
    public async Task Non_canonical_DriverReleased_alias_is_rejected_without_a_receipt()
    {
        var (tripId, _) = await SeedAsync();
        var canonical = DriverFact("DriverReservationReleased", tripId, 0, "driver-a", Guid.NewGuid(), 3);
        var alias = canonical with { MessageType = "DriverReleased" };

        var error = await Assert.ThrowsAsync<MessageHandlingException>(
            () => new TripMessageHandler(Options()).HandleAsync(alias, default));

        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
        await using var db = new TripDbContext(Options());
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == alias.MessageId));
        Assert.Equal(TripState.Matching, (await new TripRepository(db).GetAsync(tripId))!.State);
    }

    [Fact]
    public async Task MatchingFailed_payload_must_bind_result_identity_to_the_message_id()
    {
        var (tripId, _) = await SeedAsync();
        var message = MatchingFailed(tripId, 0, resultIdentity: Guid.NewGuid());

        var error = await Assert.ThrowsAsync<MessageHandlingException>(
            () => new TripMessageHandler(Options()).HandleAsync(message, default));

        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
        await using var db = new TripDbContext(Options());
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == message.MessageId));
        Assert.Equal(1, (await new TripRepository(db).GetAsync(tripId))!.Version);
    }

    [Fact]
    public async Task MatchingFailed_transaction_failure_leaves_no_receipt_and_retry_applies()
    {
        var (tripId, _) = await SeedAsync();
        var message = MatchingFailed(tripId, 0);

        await Assert.ThrowsAsync<IOException>(
            () => new TripMessageHandler(Options(new FailSave())).HandleAsync(message, default));

        await using (var db = new TripDbContext(Options()))
        {
            Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == message.MessageId));
            Assert.Equal(TripState.Matching, (await new TripRepository(db).GetAsync(tripId))!.State);
        }

        await new TripMessageHandler(Options()).HandleAsync(message, default);
        await using var verify = new TripDbContext(Options());
        Assert.Equal(TripState.MatchFailed, (await new TripRepository(verify).GetAsync(tripId))!.State);
    }

    [Fact]
    public async Task PreAcceptanceReleaseOpensCanonicalNextRoundAndStagesOneOrdinaryRequest()
    {
        var (tripId, _) = await SeedAsync();
        var handler = new TripMessageHandler(Options());
        var released = Guid.NewGuid();
        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 0, "driver-a", released, 2), default);
        var release = DriverFact("DriverReservationReleased", tripId, 0, "driver-a", released, 3);
        await handler.HandleAsync(release, default);

        await using var db = new TripDbContext(Options());
        var saved = (await new TripRepository(db).GetAsync(tripId))!;
        Assert.Equal(TripState.Matching, saved.State);
        Assert.Equal(1, saved.MatchingRound);
        Assert.Null(saved.AssignedDriverId);
        Assert.Null(saved.ReservationId);

        var rows = await db.Outbox.Where(x => x.AggregateId == tripId && x.MessageType == "RideRequested").ToListAsync();
        var staged = Assert.Single(rows);
        Assert.Equal("ride.requested", staged.RoutingKey);
        Assert.Equal(saved.Version, staged.AggregateVersion);
        using (var payload = JsonDocument.Parse(staged.Payload))
        {
            Assert.Equal(1, payload.RootElement.GetProperty("matchingRound").GetInt32());
            Assert.Equal(released, payload.RootElement.GetProperty("sourceReservationId").GetGuid());
        }

        // A new transport identity replaying the same conclusive release cannot
        // manufacture a second admission.
        await handler.HandleAsync(DriverFact("DriverReservationReleased", tripId, 0,
            "driver-a", released, 3, Guid.NewGuid()), default);
        await using (var replay = new TripDbContext(Options()))
            Assert.Single(await replay.Outbox.Where(x => x.AggregateId == tripId &&
                x.MessageType == "RideRequested").ToListAsync());

        var newer = Guid.NewGuid();
        await handler.HandleAsync(DriverFact("DriverReserved", tripId, 1, "driver-b", newer, 4), default);
        await using var assigned = new TripDbContext(Options());
        var current = (await new TripRepository(assigned).GetAsync(tripId))!;
        Assert.Equal(TripState.DriverReserved, current.State);
        Assert.Equal(1, current.MatchingRound);
        Assert.Equal(newer, current.ReservationId);

        // The superseded round's release cannot clear the newer assignment.
        await handler.HandleAsync(DriverFact("DriverReservationReleased", tripId, 0,
            "driver-a", released, 5, Guid.NewGuid()), default);
        await using var fenced = new TripDbContext(Options());
        var after = (await new TripRepository(fenced).GetAsync(tripId))!;
        Assert.Equal(TripState.DriverReserved, after.State);
        Assert.Equal(newer, after.ReservationId);
    }

    [Fact]
    public async Task MatchingFailed_routes_to_matching_queue_and_duplicate_delivery_has_one_effect()
    {
        var (tripId, _) = await SeedAsync();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var factory = new ConnectionFactory
        { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var publisherConnection = await factory.CreateConnectionAsync();
        await using (var topology = await publisherConnection.CreateChannelAsync())
            await RabbitTopologyV1.DeclareAsync(topology);
        await using var consumerConnection = await factory.CreateConnectionAsync();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(45));
        var acknowledged = 0;
        var both = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var run = ManualAckConsumer.RunAsync<JsonElement>(consumerConnection, "trip.matching.events.v1",
            new TripMessageHandler(Options()).HandleAsync, deadline.Token,
            onAcknowledged: () => { if (Interlocked.Increment(ref acknowledged) == 2) both.TrySetResult(); });
        var message = MatchingFailed(tripId, 0);
        await using var publisher = await ConfirmedPublisher.CreateAsync(publisherConnection);
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(
            RabbitTopologyV1.EventsExchange, "matching.failed", message, deadline.Token));
        await Task.Delay(500, deadline.Token);
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(
            RabbitTopologyV1.EventsExchange, "matching.failed", message, deadline.Token));
        await both.Task.WaitAsync(deadline.Token);
        await deadline.CancelAsync();
        try { await run; } catch (OperationCanceledException) { }

        await using var db = new TripDbContext(Options());
        Assert.Equal(TripState.MatchFailed, (await new TripRepository(db).GetAsync(tripId))!.State);
        Assert.Equal(2, (await new TripRepository(db).GetAsync(tripId))!.Version);
        Assert.Single(await db.MessageReceipts.Where(x => x.TripId == tripId).ToListAsync());
    }

    private sealed class FailSave : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData eventData,
            InterceptionResult<int> result, CancellationToken cancellationToken = default) =>
            throw new IOException("Injected before commit");
    }
}
