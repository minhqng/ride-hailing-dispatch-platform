using System.Data.Common;
using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverSessionRecoveryTests(DriverPostgresFixture pg) : IAsyncLifetime
{
    private readonly RedisTestHost redis = new();
    public Task InitializeAsync() => redis.InitializeAsync();
    public Task DisposeAsync() => redis.DisposeAsync();
    private DriverSessionRecoveryService Service(DbContextOptions<DriverDbContext>? options = null) =>
        new(options ?? pg.PgOptions(), TimeProvider.System, redis.Updater);

    private async Task<string> Seed(string status = DriverRowStatuses.Offline, int version = 7)
    {
        var id = "session-recovery-" + Guid.NewGuid().ToString("N");
        var assigned = status is DriverRowStatuses.Reserved or DriverRowStatuses.OnTrip;
        await using var db = new DriverDbContext(pg.PgOptions());
        db.Drivers.Add(DriverRecord.Create(id, status, version,
            assigned ? Guid.NewGuid() : null, assigned ? Guid.NewGuid() : null, DateTime.UtcNow));
        await db.SaveChangesAsync();
        return id;
    }

    [Fact]
    public async Task Concurrent_epoch_version_CAS_has_exactly_one_winner_and_operation_replay_does_not_rotate()
    {
        var id = await Seed();
        var service = Service();
        var requests = Enumerable.Range(0, 12).Select(_ => new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, 7)).ToArray();
        var results = await Task.WhenAll(requests.Select(r => service.RecoverAsync(id, r)));
        var winner = Assert.Single(results, r => r.Status == DriverSessionRecoveryStatus.Granted);
        Assert.Equal(11, results.Count(r => r.Status == DriverSessionRecoveryStatus.Conflict));
        Assert.Equal(1, winner.Grant!.Epoch);
        Assert.True(Guid.TryParse(winner.Grant.SessionId, out _));
        var request = requests.Single(r => r.RequestId == winner.Grant.RequestId);
        Assert.Equal(winner, await service.RecoverAsync(id, request));
        Assert.Equal(winner, await new DriverSessionRecoveryService(pg.PgOptions(), TimeProvider.System).LookupAsync(id, request.RequestId));
        Assert.Equal(DriverSessionRecoveryStatus.Conflict, (await service.RecoverAsync(id, request with { ExpectedVersion = 8 })).Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        Assert.Single(await db.SessionRecoveries.Where(x => x.DriverId == id).ToListAsync());
    }

    [Theory]
    [InlineData(DriverRowStatuses.Offline)] [InlineData(DriverRowStatuses.Available)]
    [InlineData(DriverRowStatuses.Reserved)] [InlineData(DriverRowStatuses.OnTrip)]
    public async Task Recovery_preserves_every_business_field_and_retires_earlier_grant(string status)
    {
        var id = await Seed(status);
        await using var db = new DriverDbContext(pg.PgOptions());
        var before = (await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id));
        var service = Service();
        var firstRequest = new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, before.Version);
        var first = await service.RecoverAsync(id, firstRequest);
        Assert.Equal(DriverSessionRecoveryStatus.Granted, first.Status);
        var second = await service.RecoverAsync(id, new(Guid.NewGuid(), 1, before.Version));
        Assert.Equal(2, second.Grant!.Epoch);
        Assert.NotEqual(first.Grant!.SessionId, second.Grant.SessionId);
        Assert.Equal(DriverSessionRecoveryStatus.Retired, (await service.LookupAsync(id, firstRequest.RequestId)).Status);
        Assert.Equal(DriverSessionRecoveryStatus.Retired, (await service.RecoverAsync(id, firstRequest)).Status);
        Assert.Equal(DriverSessionRecoveryStatus.NotFound, (await service.LookupAsync("foreign-" + id, firstRequest.RequestId)).Status);
        var after = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        Assert.Equal(before.Status, after.Status);
        Assert.Equal(before.Version, after.Version);
        Assert.Equal(before.ReservationId, after.ReservationId);
        Assert.Equal(before.ReservedTripId, after.ReservedTripId);
        Assert.Equal(before.UpdatedAt, after.UpdatedAt);
        Assert.Equal(-1, after.LifecycleSequenceNo);
    }

    [Fact]
    public async Task Epoch_and_version_are_both_required_and_no_legacy_or_forged_session_can_mutate_after_recovery()
    {
        var id = await Seed();
        var service = Service();
        Assert.Equal(DriverSessionRecoveryStatus.Conflict, (await service.RecoverAsync(id, new(Guid.NewGuid(), 0, 8))).Status);
        Assert.Equal(DriverSessionRecoveryStatus.Conflict, (await service.RecoverAsync(id, new(Guid.NewGuid(), 1, 7))).Status);
        var grant = (await service.RecoverAsync(id, new(Guid.NewGuid(), 0, 7))).Grant!;
        var online = new GoOnlineService(pg.PgOptions(), TimeProvider.System, redis.Updater);
        var offline = DriverBuilders.GoOfflineService(pg.PgOptions(), TimeProvider.System);
        LocationSample Sample(string session, long sequence) => new(Guid.NewGuid().ToString(), session, sequence, DateTime.UtcNow, 10.76, 106.66, 5);
        Assert.IsType<GoOnlineOutcome.StaleCommand>(await online.GoOnlineAsync(new(id, Sample("old-session", 99))));
        Assert.IsType<GoOnlineOutcome.StaleCommand>(await online.GoOnlineAsync(new(id, Sample("forged", 0), grant.Epoch)));
        Assert.IsType<GoOnlineOutcome.WentOnline>(await online.GoOnlineAsync(new(id, Sample(grant.SessionId, 0), grant.Epoch)));
        Assert.IsType<GoOfflineOutcome.StaleCommand>(await offline.GoOfflineCurrentAsync(new(id, grant.SessionId, 1, "old-epoch", 0)));
        Assert.IsType<GoOfflineOutcome.StaleCommand>(await offline.GoOfflineCurrentAsync(new(id, "forged", 1, "wrong-session", grant.Epoch)));
        var ingress = new DriverLocationIngressService(pg.PgOptions(), redis.Updater, TimeProvider.System);
        Assert.Equal(DriverLocationIngressStatus.Stale, (await ingress.AcceptAsync(id, Sample(grant.SessionId, 1), 0)).Status);
        var sample = Sample(grant.SessionId, 1);
        Assert.Equal(DriverLocationIngressStatus.Accepted, (await ingress.AcceptAsync(id, sample, grant.Epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Accepted, (await ingress.AcceptAsync(id, sample, grant.Epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale, (await ingress.AcceptAsync(id, sample with { Lat = 10.77 }, grant.Epoch)).Status);
        await redis.Db.KeyDeleteAsync(redis.MetaKey(id));
        Assert.Equal(ProjectionResult.Applied, (await ingress.AcceptAsync(id, sample, grant.Epoch)).Projection!.Result);
        await using (var db = new DriverDbContext(pg.PgOptions()))
        {
            var row = await db.Drivers.SingleAsync(r => r.DriverId == id);
            Assert.Equal(1, row.LocationSequenceNo);
            Assert.Equal(sample.MessageId, row.LocationMessageId);
            Assert.Equal(8, row.Version);
        }
        var second = (await service.RecoverAsync(id, new(Guid.NewGuid(), grant.Epoch, 8))).Grant!;
        Assert.Equal(DriverLocationIngressStatus.Stale, (await ingress.AcceptAsync(id, Sample(grant.SessionId, 100), grant.Epoch)).Status);
        Assert.IsType<GoOnlineOutcome.StaleCommand>(await online.GoOnlineAsync(new(id, Sample(grant.SessionId, 100), grant.Epoch)));
        Assert.IsType<GoOfflineOutcome.StaleCommand>(await offline.GoOfflineCurrentAsync(new(id, grant.SessionId, 100, "retired", grant.Epoch)));
        // A delayed already-accepted old projection cannot replace new-epoch Redis.
        Assert.Equal(ProjectionResult.IgnoredAsStale,
            (await redis.Updater.UpdateAsync(id, DriverStatus.Available, 8, sample, default, grant.Epoch)).Result);
        Assert.IsType<GoOfflineOutcome.WentOffline>(await offline.GoOfflineCurrentAsync(new(id, second.SessionId, 0, "offline-new", second.Epoch)));
    }

    [Fact]
    public async Task Lost_commit_response_is_unknown_and_durable_lookup_reconciles_without_new_epoch()
    {
        var id = await Seed();
        var options = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(pg.ConnectionString)
            .AddInterceptors(new LoseCommitResponse()).Options;
        var request = new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, 7);
        Assert.Equal(DriverSessionRecoveryStatus.Unknown, (await Service(options).RecoverAsync(id, request)).Status);
        var recovered = await Service().LookupAsync(id, request.RequestId);
        Assert.Equal(DriverSessionRecoveryStatus.Granted, recovered.Status);
        Assert.Equal(1, recovered.Grant!.Epoch);
        Assert.Equal(recovered, await Service().RecoverAsync(id, request));
    }

    [Fact]
    public async Task Failed_save_rolls_back_epoch_and_operation_atomically()
    {
        var id = await Seed();
        var options = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(pg.ConnectionString)
            .AddInterceptors(new FailSave()).Options;
        var request = new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, 7);
        Assert.Equal(DriverSessionRecoveryStatus.Unavailable, (await Service(options).RecoverAsync(id, request)).Status);
        Assert.Equal(DriverSessionRecoveryStatus.NotFound, (await Service().LookupAsync(id, request.RequestId)).Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        Assert.Equal(0, (await db.Drivers.SingleAsync(r => r.DriverId == id)).SessionEpoch);
        Assert.Equal(DriverSessionRecoveryStatus.Granted, (await Service().RecoverAsync(id, request)).Status);
    }

    [Fact]
    public async Task Location_acceptance_and_recovery_serialize_at_authority_and_delayed_projection_keeps_new_epoch()
    {
        var id = await Seed(DriverRowStatuses.Available);
        var service = Service();
        var grant = (await service.RecoverAsync(id, new(Guid.NewGuid(), 0, 7))).Grant!;
        var sample = new LocationSample("race-location", grant.SessionId, 0, DateTime.UtcNow, 10.76, 106.66, 5);
        var ingress = new DriverLocationIngressService(pg.PgOptions(), redis.Updater, TimeProvider.System);
        var location = ingress.AcceptAsync(id, sample, grant.Epoch);
        var recovery = service.RecoverAsync(id, new(Guid.NewGuid(), grant.Epoch, 7));
        await Task.WhenAll(location, recovery);
        var locationResult = await location;
        var recoveryResult = await recovery;
        Assert.Contains(locationResult.Status, new[] { DriverLocationIngressStatus.Accepted, DriverLocationIngressStatus.Stale });
        Assert.Equal(DriverSessionRecoveryStatus.Granted, recoveryResult.Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(r => r.DriverId == id);
        Assert.Equal(2, row.SessionEpoch);
        Assert.Null(row.LocationSequenceNo);
        Assert.Equal(7, row.Version);
        Assert.Equal("AVAILABLE", row.Status);
        Assert.Equal("2", (string?)await redis.Db.HashGetAsync(redis.MetaKey(id), "sessionEpoch"));
        Assert.Equal(ProjectionResult.IgnoredAsStale,
            (await redis.Updater.UpdateAsync(id, DriverStatus.Available, 7, sample, default, grant.Epoch)).Result);
    }

    [Fact]
    public async Task Legacy_upgrade_preserves_fence_and_positive_epochs_block_destructive_rollback()
    {
        var database = "sessionmig" + Guid.NewGuid().ToString("N");
        await using (var admin = new NpgsqlConnection(pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var create = new NpgsqlCommand($"CREATE DATABASE \"{database}\"", admin);
            await create.ExecuteNonQueryAsync();
        }
        var connection = new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = database }.ConnectionString;
        var options = pg.PgOptions(connection);
        const string prior = "20261018103000_AddDriverLifecycleCommandFence";
        const string id = "legacy-recovery-upgrade";
        await using (var db = new DriverDbContext(options))
            await db.GetService<IMigrator>().MigrateAsync(prior);
        await using (var raw = new NpgsqlConnection(connection))
        {
            await raw.OpenAsync();
            await using var seed = new NpgsqlCommand("""
                INSERT INTO drivers(driver_id,status,version,created_at,updated_at,lifecycle_session_id,
                    lifecycle_sequence_no,lifecycle_message_id,lifecycle_captured_at,lifecycle_command)
                VALUES ('legacy-recovery-upgrade','OFFLINE',7,now(),now(),'legacy-original',8,'legacy-offline',now(),'GO_OFFLINE')
                """, raw);
            await seed.ExecuteNonQueryAsync();
        }
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.MigrateAsync();
            var row = await db.Drivers.SingleAsync(r => r.DriverId == id);
            Assert.Equal(0, row.SessionEpoch);
            Assert.Equal("legacy-original", row.LifecycleSessionId);
            Assert.Equal(8, row.LifecycleSequenceNo);
            Assert.Equal("legacy-offline", row.LifecycleMessageId);
            Assert.Equal("GO_OFFLINE", row.LifecycleCommand);
            Assert.Equal(7, row.Version);
            // Before any grant exists the schema can safely return to the
            // legacy fence. Re-upgrade preserves the same original session.
            await db.GetService<IMigrator>().MigrateAsync(prior);
            await db.Database.MigrateAsync();
        }
        var request = new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, 7);
        var service = new DriverSessionRecoveryService(options, TimeProvider.System);
        var granted = await service.RecoverAsync(id, request);
        Assert.Equal(DriverSessionRecoveryStatus.Granted, granted.Status);
        await using (var db = new DriverDbContext(options))
        {
            var failure = await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>().MigrateAsync(prior));
            Assert.Equal(PostgresErrorCodes.RaiseException, failure.SqlState);
            Assert.Contains("explicit fenced rollback", failure.MessageText);
        }
        Assert.Equal(granted, await service.LookupAsync(id, request.RequestId));
        await using var surviving = new DriverDbContext(options);
        // The refused downgrade still dropped the profile columns (their Down
        // commits before the session fence guard fires); project only the
        // asserted columns so the check works at the post-guard schema.
        var after = await surviving.Drivers.Where(r => r.DriverId == id)
            .Select(d => new { d.SessionEpoch, d.Version, d.Status }).SingleAsync();
        Assert.Equal(1, after.SessionEpoch);
        Assert.Equal(7, after.Version);
        Assert.Equal("OFFLINE", after.Status);
    }

    private sealed class LoseCommitResponse : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction transaction, TransactionEndEventData eventData,
            CancellationToken cancellationToken = default) => throw new IOException("Injected lost commit response");
    }
    private sealed class FailSave : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData eventData,
            InterceptionResult<int> result, CancellationToken cancellationToken = default) => throw new TimeoutException("Injected failed save");
    }
}
