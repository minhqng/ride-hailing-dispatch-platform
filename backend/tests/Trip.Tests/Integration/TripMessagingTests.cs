using System.Text.Json;
using System.Net.Http.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripMessagingTests(TripPostgresFixture fixture)
{
    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;
    private TripMessageHandler Handler => new(Options);
    private async Task<Trip.Domain.Trip> Seed()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(), new GeoPoint(10, 106),
            new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }
    private static MessageEnvelopeV1<JsonElement> Message(string type, TripIntegrationFact fact, long version = 1) =>
        new(Guid.NewGuid(), type, 1, DateTimeOffset.UtcNow, "flow-test", "cause-test",
            type.StartsWith("Driver") ? fact.DriverId! : fact.TripId.ToString("D"), version,
            JsonSerializer.SerializeToElement(type == "DriverAccepted" ? fact with { OperationId = fact.OperationId ?? Guid.NewGuid() } : fact,
                new JsonSerializerOptions(JsonSerializerDefaults.Web)));

    [Fact]
    public async Task Unversioned_legacy_Driver_receipt_requires_reconciliation_without_new_effect()
    {
        var trip = await Seed();
        await using var db = new TripDbContext(Options);
        db.MessageReceipts.Add(new TripMessageReceipt { MessageId = Guid.NewGuid(), TripId = trip.TripId,
            MessageType = "DriverReleased", Fingerprint = "legacy", Payload = "{}", CorrelationId = "old",
            Outcome = "NoOp", CommittedAt = DateTime.UtcNow });
        await db.SaveChangesAsync();
        var message = Message("DriverReserved", new(trip.TripId, 0, "legacy-driver", Guid.NewGuid()), 2);
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => Handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.UnknownSideEffect, error.Failure);
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == message.MessageId));
        Assert.Equal(TripState.Matching, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
    }

    [Theory]
    [InlineData("driver-other", 1)]
    [InlineData("driver-schema", 0)]
    public async Task Invalid_source_identity_or_version_cannot_change_Trip(string aggregateId, long version)
    {
        var trip = await Seed();
        var message = Message("DriverReserved", new(trip.TripId, 0, "driver-schema", Guid.NewGuid()))
            with { AggregateId = aggregateId, AggregateVersion = version };
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => Handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
        await using var db = new TripDbContext(Options);
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == message.MessageId));
        Assert.Equal(1, (await new TripRepository(db).GetAsync(trip.TripId))!.Version);
    }

    [Fact]
    public async Task Released_reservation_cannot_reappear_with_new_message_identity()
    {
        var trip = await Seed();
        var old = new TripIntegrationFact(trip.TripId, 0, "driver-released", Guid.NewGuid());
        await Handler.HandleAsync(Message("DriverReserved", old, 2), default);
        await Handler.HandleAsync(Message("DriverReservationReleased", old, 3), default);
        await Handler.HandleAsync(Message("DriverReserved", old, 2), default);
        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.Matching, saved.State);
        Assert.Null(saved.ReservationId);
        Assert.Equal(3, saved.Version);
        var newer = old with { ReservationId = Guid.NewGuid(), MatchingRound = 1 };
        await Handler.HandleAsync(Message("DriverReserved", newer, 4), default);
        await Handler.HandleAsync(Message("DriverReservationReleased", old, 3), default);
        saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(newer.ReservationId, saved.ReservationId);
        Assert.Equal(TripState.DriverReserved, saved.State);
    }

    [Fact]
    public async Task Release_arriving_before_reserve_concludes_the_exact_released_round()
    {
        var trip = await Seed();
        var old = new TripIntegrationFact(trip.TripId, 0, "driver-release-first", Guid.NewGuid());
        await Handler.HandleAsync(Message("DriverReservationReleased", old, 3), default);
        await Handler.HandleAsync(Message("DriverReserved", old, 2), default);
        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        // The exact out-of-order pair is conclusive: round 0 was released and
        // the canonical next round is open. The old reservation never becomes
        // current again.
        Assert.Equal(TripState.Matching, saved.State);
        Assert.Equal(1, saved.MatchingRound);
        Assert.Null(saved.AssignedDriverId);
        Assert.Null(saved.ReservationId);
        var staged = Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "RideRequested").ToListAsync());
        using var payload = JsonDocument.Parse(staged.Payload);
        Assert.Equal(1, payload.RootElement.GetProperty("matchingRound").GetInt32());
        Assert.Equal(old.ReservationId, payload.RootElement.GetProperty("sourceReservationId").GetGuid());
    }

    [Fact]
    public async Task Production_host_consumes_progress_and_Rider_refetch_returns_canonical_snapshot()
    {
        var trip = await Seed();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var uri = new Uri(broker.GetConnectionString());
        var credentials = uri.UserInfo.Split(':');
        await using var factory = new TripApiFactory();
        await using var host = factory.WithWebHostBuilder(builder =>
        {
            builder.UseSetting("Messaging:Enabled", "true");
            builder.UseSetting("Messaging:Host", uri.Host);
            builder.UseSetting("Messaging:Port", uri.Port.ToString());
            builder.UseSetting("Messaging:Username", Uri.UnescapeDataString(credentials[0]));
            builder.UseSetting("Messaging:Password", Uri.UnescapeDataString(credentials[1]));
            builder.ConfigureTestServices(services =>
            {
                var old = services.Single(x => x.ServiceType == typeof(DbContextOptions<TripDbContext>));
                services.Remove(old);
                services.AddDbContext<TripDbContext>(o => o.UseNpgsql(fixture.ConnectionString));
            });
        });
        using var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", trip.RiderId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        while (!(await client.GetAsync("/health/ready", deadline.Token)).IsSuccessStatusCode)
            await Task.Delay(100, deadline.Token);
        await using var connection = await new ConnectionFactory { Uri = uri }.CreateConnectionAsync(deadline.Token);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.EventsExchange,
            "matching.progressed", Message("MatchingProgressed", new(trip.TripId, 0, Stage: "S1", Status: "OPEN"), 2), deadline.Token));
        Trip.Api.TripSnapshotDto? snapshot;
        do
        {
            snapshot = await client.GetFromJsonAsync<Trip.Api.TripSnapshotDto>($"/rides/{trip.TripId}", deadline.Token);
            if (snapshot?.MatchingStage != "S1") await Task.Delay(100, deadline.Token);
        } while (snapshot?.MatchingStage != "S1");
        Assert.Equal("MATCHING", snapshot.State);
        Assert.Equal(2, snapshot.StatusVersion);
        Assert.Null(snapshot.ReservationId);
    }

    [Fact]
    public async Task Concurrent_duplicate_commits_once_and_changed_content_conflicts()
    {
        var trip = await Seed();
        var fact = new TripIntegrationFact(trip.TripId, 0, "driver-async", Guid.NewGuid());
        var message = Message("DriverReserved", fact);
        await Task.WhenAll(Handler.HandleAsync(message, default), Handler.HandleAsync(message, default));
        await Handler.HandleAsync(message with { CorrelationId = "retried-trace" }, default);
        var changed = message with { Payload = Message("DriverReserved", fact with { ReservationId = Guid.NewGuid() }).Payload };
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => Handler.HandleAsync(changed, default));
        Assert.Equal(FailureClass.DomainConflict, error.Failure);
        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(2, saved.Version);
        Assert.Equal(fact.ReservationId, saved.ReservationId);
        var receipt = Assert.Single(await db.MessageReceipts.Where(x => x.TripId == trip.TripId).ToListAsync());
        Assert.Equal("flow-test", receipt.CorrelationId);
        Assert.Equal("cause-test", receipt.CausationId);
    }

    [Fact]
    public async Task S0_exhausted_S1_winner_and_stale_progress_never_overwrites_assignment()
    {
        var trip = await Seed();
        await Handler.HandleAsync(Message("MatchingProgressed", new(trip.TripId, 0, Stage: "S0", Status: "EXHAUSTED"), 1), default);
        await Handler.HandleAsync(Message("MatchingProgressed", new(trip.TripId, 0, Stage: "S1", Status: "OPEN"), 2), default);
        await using (var db = new TripDbContext(Options))
        {
            var snapshot = Trip.Api.TripSnapshotDto.FromDomain((await new TripRepository(db).GetAsync(trip.TripId))!);
            Assert.Equal("S1", snapshot.MatchingStage);
            Assert.Equal("MATCHING", snapshot.State);
        }
        var reservation = Guid.NewGuid();
        await Handler.HandleAsync(Message("DriverReserved", new(trip.TripId, 0, "winner", reservation)), default);
        await Handler.HandleAsync(Message("MatchingProgressed", new(trip.TripId, 0, Stage: "S0", Status: "OPEN"), 1), default);
        await Handler.HandleAsync(Message("DriverReserved", new(trip.TripId, 9, "stale", Guid.NewGuid())), default);
        await using var verify = new TripDbContext(Options);
        var saved = (await new TripRepository(verify).GetAsync(trip.TripId))!;
        Assert.Equal("S1", saved.MatchingStage);
        Assert.Equal(reservation, saved.ReservationId);
        Assert.Equal(4, saved.Version);
    }

    [Fact]
    public async Task Rescue_replacement_release_before_reserve_terminalizes_and_notifies_matching()
    {
        var trip = await Seed();
        await using (var setup = new TripDbContext(Options))
            Assert.Equal(1, await setup.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE trips SET state = 'MATCHING', matching_round = 1, rescue_count = 1,
                    assigned_driver_id = NULL, reservation_id = NULL, version = version + 1
                WHERE trip_id = {trip.TripId}
                """));
        var released = new TripIntegrationFact(trip.TripId, 1, "rescue-driver", Guid.NewGuid());
        await Handler.HandleAsync(Message("DriverReservationReleased", released, 3), default);
        await Handler.HandleAsync(Message("DriverReserved", released, 2), default);

        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.Cancelled, saved.State);
        Assert.Equal(TripCancellationReason.RescueNoDriver, saved.CancellationReason);
        Assert.Equal(1, saved.MatchingRound);
        var staged = Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "MatchingCancellationRequested").ToListAsync());
        Assert.Equal("ride.matching-cancelled", staged.RoutingKey);
        using var payload = JsonDocument.Parse(staged.Payload);
        Assert.Equal(1, payload.RootElement.GetProperty("matchingRound").GetInt32());
    }

    [Fact]
    public async Task Reserved_progress_is_informational_and_never_assigns_a_driver()
    {
        var trip = await Seed();
        await Handler.HandleAsync(Message("MatchingProgressed",
            new(trip.TripId, 0, Stage: "S0", Status: "RESERVED"), 1), default);
        await using (var db = new TripDbContext(Options))
        {
            var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
            Assert.Equal(TripState.Matching, saved.State);
            Assert.Equal("S0", saved.MatchingStage);
            Assert.Equal("RESERVED", saved.MatchingStatus);
            Assert.Null(saved.AssignedDriverId);
        }

        // A stale progress fact cannot move the recorded stage backwards.
        await Handler.HandleAsync(Message("MatchingProgressed",
            new(trip.TripId, 0, Stage: "S0", Status: "OPEN"), 1), default);
        var reservation = Guid.NewGuid();
        await Handler.HandleAsync(Message("DriverReserved", new(trip.TripId, 0, "winner", reservation)), default);
        await using var verify = new TripDbContext(Options);
        var final = (await new TripRepository(verify).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.DriverReserved, final.State);
        Assert.Equal(reservation, final.ReservationId);
        Assert.Equal("RESERVED", final.MatchingStatus);
    }

    [Fact]
    public async Task Cancelled_late_reservation_and_payment_are_durable_without_reactivation()
    {
        var trip = await Seed();
        await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        var fact = new TripIntegrationFact(trip.TripId, 0, "late", Guid.NewGuid());
        await Handler.HandleAsync(Message("DriverReserved", fact), default);
        await Handler.HandleAsync(Message("DriverReserved", fact), default); // Different messageId, same logical obligation.
        await Handler.HandleAsync(Message("PaymentAuthorized", new(trip.TripId, OperationKey: "old-operation")), default);
        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.Cancelled, saved.State);
        Assert.False(saved.IsPaymentAuthorized);
        Assert.Single(await db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
        Assert.Single(await db.MessageReceipts.Where(x => x.TripId == trip.TripId && x.Outcome == "PendingWorkflow").ToListAsync());
    }

    [Fact]
    public async Task Out_of_order_acceptance_rolls_back_receipt_then_recovers_after_reservation()
    {
        var trip = await Seed();
        var fact = new TripIntegrationFact(trip.TripId, 0, "driver-order", Guid.NewGuid());
        var accepted = Message("DriverAccepted", fact, 2);
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => Handler.HandleAsync(accepted, default));
        Assert.Equal(FailureClass.TransientDependency, error.Failure);
        await using var db = new TripDbContext(Options);
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == accepted.MessageId));
        await Handler.HandleAsync(Message("DriverReserved", fact), default);
        await Handler.HandleAsync(accepted, default);
        Assert.Equal(TripState.DriverAccepted, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
    }

    [Fact]
    public async Task Failed_transaction_does_not_leave_receipt_or_assignment()
    {
        var trip = await Seed();
        var message = Message("DriverReserved", new(trip.TripId, 0, "rollback", Guid.NewGuid()));
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(fixture.ConnectionString)
            .AddInterceptors(new FailSave()).Options;
        await Assert.ThrowsAsync<IOException>(() => new TripMessageHandler(options).HandleAsync(message, default));
        await using var db = new TripDbContext(Options);
        Assert.False(await db.MessageReceipts.AnyAsync(x => x.MessageId == message.MessageId));
        Assert.Equal(TripState.Matching, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
        await Handler.HandleAsync(message, default);
        Assert.Equal(TripState.DriverReserved, (await new TripRepository(db).GetAsync(trip.TripId))!.State);
    }
    private sealed class FailSave : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData eventData,
            InterceptionResult<int> result, CancellationToken cancellationToken = default) => throw new IOException("Injected before commit");
    }

    [Fact]
    public async Task Real_broker_redelivers_after_commit_before_ACK_with_one_durable_effect()
    {
        var trip = await Seed();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var factory = new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()), AutomaticRecoveryEnabled = false };
        await using var publisherConnection = await factory.CreateConnectionAsync();
        await using (var topology = await publisherConnection.CreateChannelAsync()) await RabbitTopologyV1.DeclareAsync(topology);
        await using var consumerConnection = await factory.CreateConnectionAsync();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var committed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var run = ManualAckConsumer.RunAsync<JsonElement>(consumerConnection, "trip.driver.events.v1", async (message, ct) =>
        {
            await Handler.HandleAsync(message, ct);
            committed.TrySetResult();
            await Task.Delay(Timeout.Infinite, ct); // Kill transport while handler waits before returning/ACK.
        }, deadline.Token);
        var message = Message("DriverReserved", new(trip.TripId, 0, "broker-driver", Guid.NewGuid()));
        await using var publisher = await ConfirmedPublisher.CreateAsync(publisherConnection);
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.EventsExchange, "driver.reserved", message, deadline.Token));
        await committed.Task.WaitAsync(deadline.Token);
        await consumerConnection.CloseAsync();
        await Assert.ThrowsAnyAsync<Exception>(() => run);
        await using var replayConnection = await factory.CreateConnectionAsync();
        var acked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var replay = ManualAckConsumer.RunAsync<JsonElement>(replayConnection, "trip.driver.events.v1", Handler.HandleAsync,
            deadline.Token, () => acked.TrySetResult());
        await acked.Task.WaitAsync(deadline.Token);
        await deadline.CancelAsync();
        try { await replay; } catch (OperationCanceledException) { }
        await using var db = new TripDbContext(Options);
        Assert.Equal(2, (await new TripRepository(db).GetAsync(trip.TripId))!.Version);
        Assert.Single(await db.MessageReceipts.Where(x => x.TripId == trip.TripId).ToListAsync());
    }
}
