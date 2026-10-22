using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;
using StackExchange.Redis;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverOnlineOutboxTests(DriverPostgresFixture pg, RedisTestHost redis) : IClassFixture<RedisTestHost>
{
    private static GoOnlineRequest Online(string id, int sequence = 1) => new(id,
        new("online-" + sequence, "outbox-session", sequence, DriverBuilders.T0.UtcDateTime, 10.7, 106.6, 5));

    [Fact]
    public async Task GenuineTransitionsEmitOnceButReplayAndFenceOnlyUpdatesDoNot()
    {
        var id = "online-outbox-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedOfflineAsync(pg.PgOptions(), id, 0);
        var online = new GoOnlineService(pg.PgOptions(), DriverBuilders.Clock(), redis.Updater);
        Assert.IsType<GoOnlineOutcome.WentOnline>(await online.GoOnlineAsync(Online(id)));
        Assert.IsType<GoOnlineOutcome.ReplayAlreadyOnline>(await online.GoOnlineAsync(Online(id)));
        var offline = DriverBuilders.GoOfflineService(pg.PgOptions());
        Assert.IsType<GoOfflineOutcome.WentOffline>(await offline.GoOfflineCurrentAsync(new(id, "outbox-session", 2, "offline-2")));
        Assert.IsType<GoOfflineOutcome.AlreadyOffline>(await offline.GoOfflineCurrentAsync(new(id, "outbox-session", 3, "offline-3")));
        Assert.IsType<GoOnlineOutcome.StaleCommand>(await online.GoOnlineAsync(Online(id, 2)));
        Assert.IsType<GoOnlineOutcome.WentOnline>(await online.GoOnlineAsync(Online(id, 4)));
        await using var db = new DriverDbContext(pg.PgOptions());
        var events = await db.Outbox.Where(x => x.DriverId == id).OrderBy(x => x.AggregateVersion).ToArrayAsync();
        Assert.Equal(new[] { DriverTransitionEvents.Available, DriverTransitionEvents.Offline, DriverTransitionEvents.Available }, events.Select(x => x.MessageType));
        Assert.Equal(new[] { 1, 2, 3 }, events.Select(x => x.AggregateVersion));
        Assert.All(events, x => { Assert.Null(x.ReservationId); Assert.Null(x.TripId); Assert.DoesNotContain("capturedAt", x.EnvelopeJson); Assert.DoesNotContain("latitude", x.EnvelopeJson); });
    }

    [Fact]
    public async Task RedisTimeoutAfterCommitReturnsCommittedSuccessAndOneIntent()
    {
        // Dedicated connection with a bounded command timeout. CLIENT PAUSE is a
        // server-controlled fault gate; it does not guess at an application race.
        var config = new ConfigurationOptions { AsyncTimeout = 100, SyncTimeout = 5000, ConnectTimeout = 5000 };
        config.EndPoints.Add(redis.Mux.GetEndPoints().Single());
        using var timeoutMux = await ConnectionMultiplexer.ConnectAsync(config);
        var id = "timeout-outbox-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedOfflineAsync(pg.PgOptions(), id, 0);
        await redis.Db.ExecuteAsync("CLIENT", "PAUSE", 5000, "ALL");
        try
        {
            var service = new GoOnlineService(pg.PgOptions(), DriverBuilders.Clock(),
                new DriverProjectionUpdater(timeoutMux, new()));
            var outcome = Assert.IsType<GoOnlineOutcome.WentOnline>(await service.GoOnlineAsync(Online(id)));
            Assert.Equal(ReservationProjectionResult.Degraded, outcome.Projection.Result);
            Assert.Contains("timeout", outcome.Projection.Reason);
            Assert.Equal("AVAILABLE", (await DriverSeed.LoadAsync(pg.PgOptions(), id))!.Status);
            await using var db = new DriverDbContext(pg.PgOptions());
            Assert.Single(await db.Outbox.Where(x => x.DriverId == id).ToArrayAsync());
            Assert.IsType<GoOnlineOutcome.ReplayAlreadyOnline>(await service.GoOnlineAsync(Online(id)));
        }
        finally
        {
            // Paused Redis resumes on its own; await an actual response before fixture reuse.
            await redis.Db.PingAsync();
        }
    }

    [Fact]
    public async Task OfflineReserveRaceCommitsOneValidStateAndMatchingVersionedEvent()
    {
        var id = "outbox-race-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        var app = "outbox-race-" + Guid.NewGuid().ToString("N");
        var options = pg.PgOptions(pg.ConnectionString + ";Application Name=" + app);
        await using var blocker = new DriverDbContext(pg.PgOptions());
        await using var tx = await blocker.Database.BeginTransactionAsync();
        await blocker.Database.ExecuteSqlInterpolatedAsync($"SELECT driver_id FROM drivers WHERE driver_id = {id} FOR UPDATE");
        var reserve = DriverBuilders.Service(options).ReserveAsync(new(id, Guid.NewGuid(), Guid.NewGuid(), 0));
        var offline = DriverBuilders.GoOfflineService(options).GoOfflineAsync(new(id, 0));
        await using var probe = new NpgsqlConnection(pg.ConnectionString);
        await probe.OpenAsync();
        var deadline = DateTime.UtcNow.AddSeconds(20);
        while (true)
        {
            await using var command = new NpgsqlCommand("SELECT count(*) FROM pg_stat_activity WHERE application_name = $1 AND wait_event_type = 'Lock'", probe);
            command.Parameters.AddWithValue(app);
            if ((long)(await command.ExecuteScalarAsync())! == 2) break;
            if (DateTime.UtcNow > deadline) throw new TimeoutException("Both commands did not reach the row lock gate.");
            await Task.Yield();
        }
        await tx.CommitAsync();
        await Task.WhenAll(reserve, offline);
        var reserveResult = await reserve;
        var offlineResult = await offline;
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(x => x.DriverId == id);
        var intent = Assert.Single(await db.Outbox.Where(x => x.DriverId == id).ToArrayAsync());
        Assert.Equal(1, row.Version); Assert.Equal(row.Version, intent.AggregateVersion);
        if (row.Status == "RESERVED")
        {
            Assert.IsType<ReserveDriverOutcome.Reserved>(reserveResult);
            Assert.IsType<GoOfflineOutcome.NotAvailable>(offlineResult);
            Assert.Equal(DriverTransitionEvents.Reserved, intent.MessageType);
            Assert.Equal(row.ReservationId, intent.ReservationId);
        }
        else
        {
            Assert.Equal("OFFLINE", row.Status);
            Assert.IsType<GoOfflineOutcome.WentOffline>(offlineResult);
            Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(reserveResult);
            Assert.Equal(DriverTransitionEvents.Offline, intent.MessageType);
        }
    }

    [Theory]
    [InlineData(true, false)] [InlineData(true, true)]
    [InlineData(false, false)] [InlineData(false, true)]
    public async Task OnlineOfflineOutboxFailuresRollbackBusinessAndLifecycleFence(bool online, bool afterInsert)
    {
        var id = "rollback-online-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedAsync(pg.PgOptions(), DriverRecord.Create(id, online ? "OFFLINE" : "AVAILABLE", 2, null, null, DriverBuilders.T0.UtcDateTime));
        var options = new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions()).AddInterceptors(new FailSave(afterInsert)).Options;
        if (online)
            await Assert.ThrowsAsync<InvalidOperationException>(() => new GoOnlineService(options, DriverBuilders.Clock(), redis.Updater).GoOnlineAsync(Online(id)));
        else
            await Assert.ThrowsAsync<InvalidOperationException>(() => DriverBuilders.GoOfflineService(options).GoOfflineCurrentAsync(new(id, "outbox-session", 2, "offline-command")));
        var row = (await DriverSeed.LoadAsync(pg.PgOptions(), id))!;
        Assert.Equal(online ? "OFFLINE" : "AVAILABLE", row.Status); Assert.Equal(2, row.Version);
        Assert.Null(row.LifecycleMessageId); Assert.Null(row.LifecycleCommand);
        await using var db = new DriverDbContext(pg.PgOptions());
        Assert.Empty(await db.Outbox.Where(x => x.DriverId == id).ToArrayAsync());
    }

    private sealed class FailSave(bool afterInsert) : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData data,
            InterceptionResult<int> result, CancellationToken ct = default) => afterInsert
                ? ValueTask.FromResult(result) : throw new InvalidOperationException("Injected before outbox insert");
        public override ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData data, int result,
            CancellationToken ct = default) => afterInsert
                ? throw new InvalidOperationException("Injected after insert before commit") : ValueTask.FromResult(result);
    }
}
