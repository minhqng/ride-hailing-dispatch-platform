using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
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

    [Fact]
    public async Task Legacy_release_command_is_retired_without_publishing_while_exact_intent_remains()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        const string driverId = "legacy-release-driver";
        await SeedLegacyReleaseAsync(trip, driverId, reservationId, round: 0, withIntent: true);

        Assert.True(await new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("A retired release command must never be published.")));

        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal("RETIRED", row.Status);
        Assert.Equal("OBSOLETE_RELEASE_RETIRED_INTENT_RETAINED", row.LastError);
        Assert.Null(row.PublishedAt);
        Assert.Equal(0, row.AttemptCount);

        // The durable obligation is untouched and remains the only release
        // authority input; retiring the command completed nothing.
        var intent = await db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId && x.Kind == "ReleaseReservation");
        Assert.Equal(reservationId.ToString("D"), intent.Identity);
        Assert.Equal(driverId, intent.DriverId);
        Assert.Null(intent.ConfirmedAt);
        Assert.Equal(0, (int)intent.ExecutorState);
        Assert.Equal(0, await db.DriverOperations.CountAsync(x => x.TripId == trip.TripId));
    }

    [Fact]
    public async Task Legacy_release_command_without_matching_intent_is_quarantined_not_delivered()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-orphan-driver", reservationId, round: 0, withIntent: false);

        Assert.True(await new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("An unmatched release command must not be published.")));

        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal("QUARANTINED", row.Status);
        Assert.Equal("OBSOLETE_RELEASE_NO_MATCHING_INTENT", row.LastError);
        Assert.Null(row.PublishedAt);
        Assert.False(await db.CleanupIntents.AnyAsync(x => x.TripId == trip.TripId));
    }

    [Fact]
    public async Task Legacy_release_with_conflicting_lineage_is_quarantined_without_freeing_the_reservation()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-newer-driver", reservationId, round: 1,
            withIntent: true, intentDriverId: "legacy-old-driver", intentRound: 0);

        Assert.True(await new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("A contradictory release command must not be published.")));

        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal("QUARANTINED", row.Status);
        Assert.Equal("OBSOLETE_RELEASE_NO_MATCHING_INTENT", row.LastError);
        Assert.Null((await db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
    }

    [Fact]
    public async Task Unrelated_outbox_publication_continues_after_legacy_release_retirement()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-mixed-driver", reservationId, round: 0, withIntent: true);
        var unrelated = TripOutboxMessage.Create(trip.TripId, trip.Version, "NotificationRequested",
            "notify/legacy-compat", "notification.requested", new { ResourceType = "Trip" }, DateTime.UtcNow.AddMinutes(-1));
        await using (var seed = new TripDbContext(Options))
        {
            seed.Outbox.Add(unrelated);
            await seed.SaveChangesAsync();
        }

        var relay = new TripOutbox(Options);
        Assert.True(await relay.DispatchOneAsync((_, key, _, _) =>
            Task.FromResult(key == "notification.requested" ? PublishOutcome.Confirmed : PublishOutcome.Unroutable)));
        Assert.True(await relay.DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("Only the quarantined legacy row should remain.")));

        await using var verify = new TripDbContext(Options);
        var published = await verify.Outbox.SingleAsync(x => x.MessageId == unrelated.MessageId);
        Assert.Equal("PUBLISHED", published.Status);
        var legacy = await verify.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal("RETIRED", legacy.Status);
        Assert.Null(legacy.PublishedAt);
    }

    [Fact]
    public async Task Concurrent_relays_retire_legacy_row_once_without_publishing()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-race-driver", reservationId, round: 0, withIntent: true);
        var publishCalls = 0;

        Task<bool> Dispatch() => Task.Run(() => new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
        {
            Interlocked.Increment(ref publishCalls);
            return Task.FromResult(PublishOutcome.Confirmed);
        }));
        var results = await Task.WhenAll(Dispatch(), Dispatch());

        Assert.Equal(1, results.Count(x => x));
        Assert.Equal(0, publishCalls);
        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal("RETIRED", row.Status);
        Assert.Null(row.PublishedAt);
        Assert.Equal(0, row.AttemptCount);
        Assert.Null((await db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
    }

    [Theory]
    [InlineData(true, "RETIRED", "OBSOLETE_RELEASE_RETIRED_INTENT_RETAINED")]
    [InlineData(false, "QUARANTINED", "OBSOLETE_RELEASE_NO_MATCHING_INTENT")]
    public async Task Repeated_scan_after_legacy_settlement_is_a_noop(bool withIntent,
        string expectedStatus, string expectedReason)
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-repeat-driver", reservationId, round: 0, withIntent: withIntent);
        var publishCalls = 0;
        var relay = new TripOutbox(Options);

        Assert.True(await relay.DispatchOneAsync((_, _, _, _) =>
        {
            publishCalls++;
            return Task.FromResult(PublishOutcome.Confirmed);
        }));
        Assert.False(await relay.DispatchOneAsync((_, _, _, _) =>
        {
            publishCalls++;
            return Task.FromResult(PublishOutcome.Confirmed);
        }));

        Assert.Equal(0, publishCalls);
        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver");
        Assert.Equal(expectedStatus, row.Status);
        Assert.Equal(expectedReason, row.LastError);
        Assert.Null(row.PublishedAt);
        Assert.Equal(0, row.AttemptCount);
        if (withIntent)
            Assert.Null((await db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
        else
            Assert.False(await db.CleanupIntents.AnyAsync(x => x.TripId == trip.TripId));
    }

    [Fact]
    public async Task Failed_transaction_before_commit_keeps_legacy_row_pending()
    {
        var trip = await Seed();
        var reservationId = Guid.NewGuid();
        await SeedLegacyReleaseAsync(trip, "legacy-failure-driver", reservationId, round: 0, withIntent: true);
        Guid messageId;
        await using (var lookup = new TripDbContext(Options))
            messageId = await lookup.Outbox
                .Where(x => x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver")
                .Select(x => x.MessageId).SingleAsync();

        // Real PostgreSQL failure inside the relay transaction: the compatibility
        // status must not partially commit and the row must remain publishable.
        await using (var ddl = new TripDbContext(Options))
        {
            await ddl.Database.ExecuteSqlRawAsync("""
                CREATE OR REPLACE FUNCTION trip_outbox_fail_legacy_test() RETURNS trigger
                LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'forced legacy settlement failure'; END $$;
                """);
            await ddl.Database.ExecuteSqlRawAsync(
                "DROP TRIGGER IF EXISTS trip_outbox_fail_legacy_test ON trip_outbox");
            await ddl.Database.ExecuteSqlRawAsync("""
                CREATE TRIGGER trip_outbox_fail_legacy_test BEFORE UPDATE ON trip_outbox
                FOR EACH ROW WHEN (OLD."MessageType" = 'ReleaseDriver')
                EXECUTE FUNCTION trip_outbox_fail_legacy_test();
                """);
        }
        try
        {
            await Assert.ThrowsAnyAsync<Exception>(() => new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
                throw new InvalidOperationException("A failed settlement must not publish.")));
        }
        finally
        {
            await using var ddl = new TripDbContext(Options);
            await ddl.Database.ExecuteSqlRawAsync("DROP TRIGGER IF EXISTS trip_outbox_fail_legacy_test ON trip_outbox");
            await ddl.Database.ExecuteSqlRawAsync("DROP FUNCTION IF EXISTS trip_outbox_fail_legacy_test()");
        }

        await using (var verify = new TripDbContext(Options))
        {
            var row = await verify.Outbox.SingleAsync(x => x.MessageId == messageId);
            Assert.Equal("PENDING", row.Status);
            Assert.Null(row.LastError);
            Assert.Null(row.PublishedAt);
            Assert.Equal(0, row.AttemptCount);
            Assert.Null((await verify.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId)).ConfirmedAt);
        }

        Assert.True(await new TripOutbox(Options).DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("A retired legacy row must not publish.")));
        await using var settled = new TripDbContext(Options);
        Assert.Equal("RETIRED", (await settled.Outbox.SingleAsync(x => x.MessageId == messageId)).Status);
    }

    [Fact]
    public async Task Malformed_legacy_lineage_is_quarantined_and_warned_once()
    {
        var trip = await Seed();
        var now = DateTime.UtcNow;
        var message = new TripOutboxMessage
        {
            MessageId = Guid.NewGuid(), AggregateId = trip.TripId, AggregateVersion = trip.Version,
            MessageType = "ReleaseDriver", RoutingKey = "driver.release", Payload = "{}",
            Headers = "{}", OccurredAt = now, NextAttemptAt = now, CorrelationId = trip.TripId.ToString("D")
        };
        await using (var seed = new TripDbContext(Options))
        {
            seed.Outbox.Add(message);
            await seed.SaveChangesAsync();
            await seed.Outbox.Where(x => x.AggregateId == trip.TripId && x.MessageId != message.MessageId)
                .ExecuteUpdateAsync(s => s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddDays(1)));
        }

        var logger = new CapturingLogger<TripOutbox>();
        Assert.True(await new TripOutbox(Options, logger).DispatchOneAsync((_, _, _, _) =>
            throw new InvalidOperationException("Malformed legacy lineage must not publish.")));

        var warning = Assert.Single(logger.Entries, entry => entry.Level == LogLevel.Warning);
        Assert.Contains(message.MessageId.ToString("D"), warning.Message);
        Assert.Contains(trip.TripId.ToString("D"), warning.Message);
        Assert.Contains("OBSOLETE_RELEASE_INVALID_LINEAGE", warning.Message);
        await using var db = new TripDbContext(Options);
        var row = await db.Outbox.SingleAsync(x => x.MessageId == message.MessageId);
        Assert.Equal("QUARANTINED", row.Status);
        Assert.Equal("OBSOLETE_RELEASE_INVALID_LINEAGE", row.LastError);
        Assert.Null(row.PublishedAt);
        Assert.False(await db.CleanupIntents.AnyAsync(x => x.TripId == trip.TripId));
    }

    private sealed class CapturingLogger<T> : ILogger<T>
    {
        public List<(LogLevel Level, string Message)> Entries { get; } = [];
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
        public bool IsEnabled(LogLevel logLevel) => true;
        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception,
            Func<TState, Exception?, string> formatter) =>
            Entries.Add((logLevel, formatter(state, exception)));
    }

    private async Task SeedLegacyReleaseAsync(Trip.Domain.Trip trip, string driverId, Guid reservationId,
        int round, bool withIntent, string? intentDriverId = null, int intentRound = 0)
    {
        await using var db = new TripDbContext(Options);
        if (withIntent)
        {
            db.CleanupIntents.Add(new TripCleanupIntent
            {
                TripId = trip.TripId, Kind = "ReleaseReservation", Identity = reservationId.ToString("D"),
                DriverId = intentDriverId ?? driverId, MatchingRound = intentRound,
                CreatedAt = DateTime.UtcNow
            });
        }
        db.Outbox.Add(TripOutboxMessage.Create(trip.TripId, trip.Version, "ReleaseDriver",
            "release/" + reservationId.ToString("D"), "driver.release",
            new { TripId = trip.TripId, DriverId = driverId, ReservationId = reservationId, MatchingRound = round },
            DateTime.UtcNow));
        await db.SaveChangesAsync();
        // Isolate the compatibility row from the notification intent created
        // by Seed(). Individual tests opt other rows back in when needed.
        await db.Outbox.Where(x => x.AggregateId == trip.TripId && x.MessageType != "ReleaseDriver")
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddDays(1)));
    }
}
