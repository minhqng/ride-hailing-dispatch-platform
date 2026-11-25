using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Trip.Tests.Integration;

namespace Trip.Tests.Reliability;

// W13/W14 reliability: a negative or lost publication acknowledgement must
// leave the durable outbox row retryable, never falsely PUBLISHED/SENT, and
// must preserve the deterministic message identity across retries.
[Collection(TripDatabaseCollection.Name)]
public sealed class OutboxRetryabilityTests(TripPostgresFixture fixture)
{
    private static readonly DateTime Now = new(2026, 11, 25, 8, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    [Fact]
    public async Task Failed_and_lost_confirm_publish_remains_retryable_with_same_message_identity()
    {
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-reliability-outbox",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);

        await using (var db = new TripDbContext(Options))
        {
            await db.Database.MigrateAsync();
            await new TripRepository(db).AddAsync(trip);
            // Other integration cases share the database: only this Trip's
            // newly staged notification row is due for the relay.
            await db.Outbox.Where(x => x.Status == "PENDING" && x.AggregateId != trip.TripId)
                .ExecuteUpdateAsync(s => s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddDays(1)));
        }

        Guid durableMessageId;
        await using (var db = new TripDbContext(Options))
            durableMessageId = await db.Outbox.AsNoTracking()
                .Where(x => x.AggregateId == trip.TripId)
                .Select(x => x.MessageId)
                .SingleAsync();

        var relay = new TripOutbox(Options);

        // A definite publisher failure is not a publication.
        Guid failedAttemptId = default;
        Assert.True(await relay.DispatchOneAsync((_, _, message, _) =>
        {
            failedAttemptId = message.MessageId;
            return Task.FromResult(PublishOutcome.Unknown);
        }));
        Assert.Equal(durableMessageId, failedAttemptId);

        await using (var db = new TripDbContext(Options))
        {
            var failed = await db.Outbox.AsNoTracking().SingleAsync(x => x.MessageId == durableMessageId);
            Assert.Equal("PENDING", failed.Status);
            Assert.Null(failed.PublishedAt);
            Assert.Equal(1, failed.AttemptCount);
            Assert.Equal(PublishOutcome.Unknown.ToString(), failed.LastError);
        }

        await SetDueAsync(durableMessageId);

        // A positive broker confirm whose durable mark is lost must leave the
        // row PENDING, so a crash cannot report a false PUBLISHED.
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterConfirmBeforeMark, TimeSpan.FromSeconds(20));
        var lostConfirmation = relay.DispatchOneAsync((_, _, message, _) =>
        {
            Assert.Equal(durableMessageId, message.MessageId);
            return Task.FromResult(PublishOutcome.Confirmed);
        }, faults: faults);

        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));
        await using (var db = new TripDbContext(Options))
        {
            var inFlight = await db.Outbox.AsNoTracking().SingleAsync(x => x.MessageId == durableMessageId);
            Assert.Equal("PENDING", inFlight.Status);
            Assert.Null(inFlight.PublishedAt);
        }

        barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => lostConfirmation);

        await using (var db = new TripDbContext(Options))
        {
            var lost = await db.Outbox.AsNoTracking().SingleAsync(x => x.MessageId == durableMessageId);
            Assert.Equal("PENDING", lost.Status);
            Assert.Null(lost.PublishedAt);
            Assert.Equal(1, lost.AttemptCount);
        }

        await SetDueAsync(durableMessageId);

        // The retry republishes the identical durable identity and only then
        // records PUBLISHED.
        Guid retriedId = default;
        Assert.True(await relay.DispatchOneAsync((_, _, message, _) =>
        {
            retriedId = message.MessageId;
            return Task.FromResult(PublishOutcome.Confirmed);
        }));
        Assert.Equal(durableMessageId, retriedId);

        await using (var db = new TripDbContext(Options))
        {
            var published = await db.Outbox.AsNoTracking().SingleAsync(x => x.MessageId == durableMessageId);
            Assert.Equal("PUBLISHED", published.Status);
            Assert.NotNull(published.PublishedAt);
            Assert.Equal(2, published.AttemptCount);
            Assert.Null(published.LastError);
        }
    }

    private async Task SetDueAsync(Guid messageId)
    {
        await using var db = new TripDbContext(Options);
        await db.Outbox.Where(x => x.MessageId == messageId)
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddSeconds(-1)));
    }
}
