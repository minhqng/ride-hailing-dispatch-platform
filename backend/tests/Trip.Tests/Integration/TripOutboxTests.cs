using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripOutboxTests(TripPostgresFixture fixture)
{
    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;
    private async Task<Trip.Domain.Trip> Seed()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        // Other test cases share PostgreSQL, so isolate the relay's due set.
        await db.Outbox.Where(x => x.Status == "PENDING").ExecuteUpdateAsync(s =>
            s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddDays(1)));
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(), new GeoPoint(10, 106),
            new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    [Fact]
    public async Task Trip_and_intent_rollback_together_and_noop_does_not_enqueue()
    {
        var trip = await Seed();
        await using (var db = new TripDbContext(Options))
        {
            await using var tx = await db.Database.BeginTransactionAsync();
            var loaded = (await new TripRepository(db).GetAsync(trip.TripId))!;
            loaded.CancelBeforeStart(DateTime.UtcNow);
            await new TripRepository(db).SaveAsync(loaded);
            Assert.Equal(2, await db.Outbox.CountAsync(x => x.AggregateId == trip.TripId));
            await tx.RollbackAsync();
        }
        await using var verify = new TripDbContext(Options);
        var saved = (await new TripRepository(verify).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.Matching, saved.State);
        await new TripRepository(verify).SaveAsync(saved);
        Assert.Single(await verify.Outbox.Where(x => x.AggregateId == trip.TripId).ToListAsync());
    }

    [Theory]
    [InlineData(PublishOutcome.Unknown)]
    [InlineData(PublishOutcome.Nacked)]
    [InlineData(PublishOutcome.Unroutable)]
    public async Task Unconfirmed_attempt_stays_pending_with_stable_identity(PublishOutcome result)
    {
        var trip = await Seed();
        Guid sent = default;
        var relay = new TripOutbox(Options);
        Assert.True(await relay.DispatchOneAsync((e, k, m, ct) => { sent = m.MessageId; return Task.FromResult(result); }));
        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId);
        Assert.Equal("PENDING", row.Status);
        Assert.Null(row.PublishedAt);
        Assert.Equal(1, row.AttemptCount);
        Assert.Equal(result.ToString(), row.LastError);
        row.NextAttemptAt = DateTime.UtcNow;
        await db.SaveChangesAsync();
        await relay.DispatchOneAsync((e, k, m, ct) => { Assert.Equal(sent, m.MessageId); return Task.FromResult(PublishOutcome.Confirmed); });
        await db.Entry(row).ReloadAsync();
        Assert.Equal("PUBLISHED", row.Status);
        Assert.Equal(2, row.AttemptCount);
        Assert.NotNull(row.PublishedAt);
        Assert.Null(row.LastError);
        Assert.True((await relay.InspectAsync()).AttemptCount >= 2);
    }

    [Fact]
    public async Task Crash_after_commit_before_publish_restarts_from_durable_row()
    {
        var trip = await Seed();
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(TripOutbox.BeforePublish, TimeSpan.FromSeconds(20));
        var relay = new TripOutbox(Options);
        var run = relay.DispatchOneAsync((e, k, m, ct) => throw new Exception("Must not publish"), faults: faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));
        barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => run);
        await new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) =>
        {
            Assert.Equal(trip.TripId.ToString("D"), m.AggregateId);
            return Task.FromResult(PublishOutcome.Confirmed);
        });
        await using var db = new TripDbContext(Options);
        Assert.Equal("PUBLISHED", (await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId)).Status);
    }

    [Fact]
    public async Task Concurrent_relays_skip_locked_row()
    {
        await Seed();
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(TripOutbox.BeforePublish, TimeSpan.FromSeconds(20));
        var first = new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) => Task.FromResult(PublishOutcome.Confirmed), faults: faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.False(await new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) => throw new Exception("Already claimed")));
        barrier.Continue();
        Assert.True(await first);
    }

    [Fact]
    public async Task Confirmed_publish_before_durable_mark_republishes_same_identity_after_restart()
    {
        var trip = await Seed();
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.OutboxAfterPublishBeforeMark,
            TimeSpan.FromSeconds(20));
        Guid firstPublishedId = default;
        var run = new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) =>
        {
            firstPublishedId = m.MessageId;
            return Task.FromResult(PublishOutcome.Confirmed);
        }, faults: faults);

        // Positive broker confirm happened, but the mark-sent transaction has
        // not committed yet: the row must still be PENDING.
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));
        await using (var db = new TripDbContext(Options))
        {
            var pending = await db.Outbox.AsNoTracking()
                .SingleAsync(x => x.AggregateId == trip.TripId);
            Assert.Equal("PENDING", pending.Status);
            Assert.Null(pending.PublishedAt);
        }

        barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => run);

        // A fresh relay republishes the identical durable message identity.
        Guid republishedId = default;
        Assert.True(await new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) =>
        {
            republishedId = m.MessageId;
            return Task.FromResult(PublishOutcome.Confirmed);
        }));
        Assert.Equal(firstPublishedId, republishedId);

        await using var verify = new TripDbContext(Options);
        Assert.Equal("PUBLISHED", (await verify.Outbox.AsNoTracking()
            .SingleAsync(x => x.AggregateId == trip.TripId)).Status);
    }

    [Fact]
    public async Task Real_confirm_then_crash_republishes_identical_message()
    {
        await Seed();
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterConfirmBeforeMark, TimeSpan.FromSeconds(20));
        var run = new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) => publisher.PublishAsync(e, k, m, ct), faults: faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));
        barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => run);
        Assert.True(await new TripOutbox(Options).DispatchOneAsync((e, k, m, ct) => publisher.PublishAsync(e, k, m, ct)));
        var first = await channel.BasicGetAsync("notification.commands.v1", true);
        var second = await channel.BasicGetAsync("notification.commands.v1", true);
        Assert.NotNull(first); Assert.NotNull(second);
        Assert.Equal(first.BasicProperties.MessageId, second.BasicProperties.MessageId);
        Assert.Equal(first.Body.ToArray(), second.Body.ToArray());
    }
}
