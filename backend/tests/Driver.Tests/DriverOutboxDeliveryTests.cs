using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverOutboxDeliveryTests(DriverPostgresFixture pg)
{
    private readonly ManualTimeProvider clock = new(DriverBuilders.T0);
    private static OutboxDeliveryOptions Policy(int attempts = 3) => new(attempts, TimeSpan.FromSeconds(10), TimeSpan.FromSeconds(5));
    private async Task<DbContextOptions<DriverDbContext>> Database(string? target = null)
    {
        var cs = new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = "outbox_" + Guid.NewGuid().ToString("N") };
        await using var admin = new NpgsqlConnection(pg.ConnectionString);
        await admin.OpenAsync();
        await using var create = new NpgsqlCommand($"CREATE DATABASE \"{cs.Database}\"", admin);
        await create.ExecuteNonQueryAsync();
        var options = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(cs.ConnectionString).Options;
        await using var db = new DriverDbContext(options);
        await db.GetService<IMigrator>().MigrateAsync(target);
        return options;
    }
    private DriverOutboxStore Store(DbContextOptions<DriverDbContext> options, int attempts = 3) => new(options, clock, Policy(attempts));
    private async Task<DriverOutboxRecord> Seed(DbContextOptions<DriverDbContext> options)
    {
        var id = "delivery-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedAvailableAsync(options, id, 0);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(options).ReserveAsync(new(id, Guid.NewGuid(), Guid.NewGuid(), 0)));
        await using var db = new DriverDbContext(options);
        return await db.Outbox.SingleAsync(x => x.DriverId == id);
    }

    [Fact]
    public async Task CompetingWorkersClaimOnceAndConfirmationRequiresCurrentToken()
    {
        var options = await Database(); var original = await Seed(options);
        var start = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        async Task<IReadOnlyList<DriverOutboxRecord>> Claim(string worker) { await start.Task; return await Store(options).ClaimAsync(worker, 1); }
        var a = Claim("a"); var b = Claim("b"); start.SetResult();
        var results = await Task.WhenAll(a, b);
        var lease = Assert.Single(results.SelectMany(x => x));
        Assert.Equal(1, lease.AttemptCount);
        Assert.False(await Store(options).SettleAsync(original.MessageId, "foreign", lease.LeaseToken!.Value, PublishOutcome.Confirmed));
        Assert.True(await Store(options).SettleAsync(original.MessageId, lease.WorkerId!, lease.LeaseToken.Value, PublishOutcome.Confirmed));
        Assert.False(await Store(options).SettleAsync(original.MessageId, lease.WorkerId!, lease.LeaseToken.Value, PublishOutcome.Confirmed));
        await using var db = new DriverDbContext(options);
        var sent = await db.Set<DriverOutboxRecord>().SingleAsync();
        Assert.Equal("SENT", sent.DeliveryState); Assert.NotNull(sent.ConfirmedAt);
        Assert.Equal(original.EnvelopeJson, sent.EnvelopeJson); Assert.Equal(original.MessageId, sent.MessageId);
    }

    [Fact]
    public async Task UnknownRetriesOnlyWhenDueThenExpiryReclaimsAndRejectsStaleSettlement()
    {
        var options = await Database(); var original = await Seed(options);
        var store = Store(options); var first = Assert.Single(await store.ClaimAsync("a", 1));
        Assert.True(await store.SettleAsync(first.MessageId, "a", first.LeaseToken!.Value, PublishOutcome.Unknown, "confirm-lost"));
        await using (var db = new DriverDbContext(options))
        {
            var row = await db.Set<DriverOutboxRecord>().SingleAsync();
            Assert.Equal("RETRY_WAIT", row.DeliveryState); Assert.Null(row.ConfirmedAt);
        }
        Assert.Empty(await store.ClaimAsync("b", 1));
        clock.Advance(TimeSpan.FromSeconds(5));
        var second = Assert.Single(await store.ClaimAsync("b", 1));
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.False(await store.SettleAsync(second.MessageId, "b", second.LeaseToken!.Value, PublishOutcome.Confirmed));
        var third = Assert.Single(await store.ClaimAsync("c", 1));
        Assert.Equal(3, third.AttemptCount); Assert.NotEqual(second.LeaseToken, third.LeaseToken);
        Assert.Equal(original.EnvelopeJson, third.EnvelopeJson);
        Assert.False(await store.SettleAsync(second.MessageId, "b", second.LeaseToken.Value, PublishOutcome.Confirmed));
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.Empty(await store.ClaimAsync("d", 1));
        await using var final = new DriverDbContext(options);
        var parked = await final.Set<DriverOutboxRecord>().SingleAsync();
        Assert.Equal("PARKED", parked.DeliveryState); Assert.Equal(3, parked.AttemptCount);
        Assert.Null(parked.LeaseToken); Assert.Null(parked.LeaseExpiresAt); Assert.Null(parked.WorkerId);
        Assert.Null(parked.ConfirmedAt); Assert.Equal(original.EnvelopeJson, parked.EnvelopeJson);
    }

    [Theory]
    [InlineData(PublishOutcome.Nacked)] [InlineData(PublishOutcome.Unroutable)] [InlineData(PublishOutcome.Unknown)]
    public async Task FinalUnconfirmedAttemptParksWithoutInventingConfirmation(PublishOutcome outcome)
    {
        var options = await Database(); await Seed(options);
        var store = Store(options, 1); var lease = Assert.Single(await store.ClaimAsync("a", 1));
        Assert.True(await store.SettleAsync(lease.MessageId, "a", lease.LeaseToken!.Value, outcome));
        await using var db = new DriverDbContext(options);
        var row = await db.Set<DriverOutboxRecord>().SingleAsync();
        Assert.Equal("PARKED", row.DeliveryState); Assert.Null(row.ConfirmedAt);
    }

    [Fact]
    public async Task SkipLockedAllowsIndependentRowsWithoutWaitingForBusyRow()
    {
        var options = await Database(); var busy = await Seed(options); var free = await Seed(options);
        await using var db = new DriverDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync();
        await db.Set<DriverOutboxRecord>().FromSqlInterpolated($"SELECT * FROM driver_outbox WHERE \"MessageId\" = {busy.MessageId} FOR UPDATE").ToListAsync();
        var claimed = Assert.Single(await Store(options).ClaimAsync("independent", 2).WaitAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(free.MessageId, claimed.MessageId);
        await tx.RollbackAsync();
        Assert.Single(await Store(options).ClaimAsync("other", 2));
    }

    [Fact]
    public async Task ImmutableIntentAndPopulatedDeliveryDowngradeAreDatabaseGuarded()
    {
        var options = await Database(); var original = await Seed(options);
        await using var db = new DriverDbContext(options);
        Assert.False(db.Database.HasPendingModelChanges());
        await Assert.ThrowsAsync<PostgresException>(() => db.Database.ExecuteSqlInterpolatedAsync(
            $"UPDATE driver_outbox SET \"EnvelopeJson\" = '{{}}'::jsonb WHERE \"MessageId\" = {original.MessageId}"));
        await Store(options).ClaimAsync("worker", 1);
        await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>().MigrateAsync("20261019091000_AddReservationDecisions"));
        await using var read = new DriverDbContext(options);
        Assert.Equal(original.EnvelopeJson, (await read.Set<DriverOutboxRecord>().SingleAsync()).EnvelopeJson);
        Assert.Equal("LEASED", (await read.Set<DriverOutboxRecord>().SingleAsync()).DeliveryState);
    }

    [Fact]
    public async Task PopulatedMainUpgradePreservesHistoryNegativesSessionsAndLifecycleWithoutBackfill()
    {
        var options = await Database("20261019091000_AddReservationDecisions");
        var r = Guid.NewGuid(); var trip = Guid.NewGuid();
        // The pinned legacy schema predates the Driver profile columns
        // (20261127160000_AddDriverProfile); seed it with raw SQL over the
        // pin-era column set instead of the current EF model.
        await using (var seed = new DriverDbContext(options))
        {
            await seed.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO drivers (driver_id, status, version, reservation_id, reserved_trip_id, created_at, updated_at)
                VALUES ('legacy-reserved', 'RESERVED', 7, {r}, {trip}, {DriverBuilders.T0.UtcDateTime}, {DriverBuilders.T0.UtcDateTime})
                """);
            await seed.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO drivers (driver_id, status, version, created_at, updated_at)
                VALUES ('legacy-session', 'OFFLINE', 4, {DriverBuilders.T0.UtcDateTime}, {DriverBuilders.T0.UtcDateTime})
                """);
        }
        var recovery = new DriverSessionRecoveryService(options, clock);
        var request = new DriverSessionRecoveryRequest(Guid.NewGuid(), 0, 4);
        var grant = await recovery.RecoverAsync("legacy-session", request);
        Assert.Equal(DriverSessionRecoveryStatus.Granted, grant.Status);
        await using var db = new DriverDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, reserved_at, version_at_reserve)
            VALUES ({r}, 'legacy-reserved', {trip}, {DriverBuilders.T0.UtcDateTime}, 7)
            """);
        var negative = new ReserveDriverRequest("never-existed", Guid.NewGuid(), Guid.NewGuid(), 12);
        await using (var tx = await db.Database.BeginTransactionAsync())
        {
            await ReservationDecisions.InsertAsync(db, negative, "not-found", DriverBuilders.T0.UtcDateTime, default);
            await tx.CommitAsync();
        }
        var before = await db.Database.SqlQueryRaw<string>("SELECT (to_jsonb(d) - ARRAY['display_name','vehicle_color','vehicle_model','vehicle_plate'])::text AS \"Value\" FROM drivers d ORDER BY driver_id").ToArrayAsync();
        await db.Database.MigrateAsync();
        Assert.False(db.Database.HasPendingModelChanges());
        Assert.Equal(before, await db.Database.SqlQueryRaw<string>("SELECT (to_jsonb(d) - ARRAY['display_name','vehicle_color','vehicle_model','vehicle_plate'])::text AS \"Value\" FROM drivers d ORDER BY driver_id").ToArrayAsync());
        // The profile keys are stripped above because they legitimately appear
        // with the upgrade; they must appear NULL — the upgrade never backfills.
        Assert.Equal(0, await db.Database.SqlQueryRaw<int>("SELECT count(*)::int AS \"Value\" FROM drivers WHERE display_name IS NOT NULL OR vehicle_color IS NOT NULL OR vehicle_model IS NOT NULL OR vehicle_plate IS NOT NULL").SingleAsync());
        Assert.Empty(await db.Outbox.ToArrayAsync());
        var history = await db.ReservationHistory.SingleAsync();
        Assert.Equal(r, history.ReservationId); Assert.Equal(trip, history.TripId);
        Assert.Equal(7, history.VersionAtReserve); Assert.Null(history.MatchingRound);
        Assert.Null(history.CorrelationId); Assert.Null(history.CausationId);
        Assert.Equal(grant, await recovery.RecoverAsync("legacy-session", request));
        Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(await DriverBuilders.Service(options).ReserveAsync(new("legacy-reserved", trip, r, 6)));
        Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await DriverBuilders.Service(options).ReserveAsync(negative));
        Assert.Empty(await db.Outbox.ToArrayAsync());
        // Empty, lineage-free rollback preserves all preexisting business data.
        await db.GetService<IMigrator>().MigrateAsync("20261019091000_AddReservationDecisions");
        await db.Database.MigrateAsync();
        Assert.Equal(before, await db.Database.SqlQueryRaw<string>("SELECT (to_jsonb(d) - ARRAY['display_name','vehicle_color','vehicle_model','vehicle_plate'])::text AS \"Value\" FROM drivers d ORDER BY driver_id").ToArrayAsync());
    }

    [Fact]
    public async Task FailedUpgradeRollsBackAllNewColumnsAndCanBeRetried()
    {
        var options = await Database("20261019091000_AddReservationDecisions");
        // The pinned legacy schema predates the Driver profile columns; seed it
        // with raw SQL over the pin-era column set instead of the EF model.
        await using (var seed = new DriverDbContext(options))
        {
            await seed.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO drivers (driver_id, status, version, created_at, updated_at)
                VALUES ('preserved', 'AVAILABLE', 5, {DriverBuilders.T0.UtcDateTime}, {DriverBuilders.T0.UtcDateTime})
                """);
        }
        var failing = new DbContextOptionsBuilder<DriverDbContext>(options).AddInterceptors(new FailMigration()).Options;
        await using (var db = new DriverDbContext(failing))
            await Assert.ThrowsAsync<InvalidOperationException>(() => db.Database.MigrateAsync());
        await using var clean = new DriverDbContext(options);
        Assert.Equal(0, await clean.Database.SqlQueryRaw<int>("SELECT count(*)::int AS \"Value\" FROM information_schema.columns WHERE table_name = 'driver_reservation_history' AND column_name = 'matching_round'").SingleAsync());
        Assert.Equal(0, await clean.Database.SqlQueryRaw<int>("SELECT count(*)::int AS \"Value\" FROM information_schema.tables WHERE table_name = 'driver_outbox'").SingleAsync());
        // The pinned schema predates the profile columns; project only the
        // asserted column so the check works at the pin-era schema.
        Assert.Equal(5, await clean.Drivers.Select(d => d.Version).SingleAsync());
        await clean.Database.MigrateAsync();
        Assert.False(clean.Database.HasPendingModelChanges());
    }

    private sealed class FailMigration : Microsoft.EntityFrameworkCore.Diagnostics.DbCommandInterceptor
    {
        public override ValueTask<Microsoft.EntityFrameworkCore.Diagnostics.InterceptionResult<int>> NonQueryExecutingAsync(
            System.Data.Common.DbCommand command, Microsoft.EntityFrameworkCore.Diagnostics.CommandEventData data,
            Microsoft.EntityFrameworkCore.Diagnostics.InterceptionResult<int> result, CancellationToken ct = default) =>
            command.CommandText.Contains("CREATE TABLE driver_outbox", StringComparison.Ordinal)
                ? throw new InvalidOperationException("Injected mid-migration failure") : ValueTask.FromResult(result);
    }

    [Fact]
    public async Task LineageOnlyDowngradeCannotEraseOriginalContextWithoutAnOutboxRow()
    {
        var options = await Database(); var r = Guid.NewGuid(); var trip = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, "lineage-retention", 3, r, trip);
        await using var db = new DriverDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE driver_reservation_history SET matching_round = 4, correlation_id = 'original', causation_id = 'reserve-command' WHERE reservation_id = {r}");
        Assert.Empty(await db.Outbox.ToArrayAsync());
        // W10 adds a second down-migration epoch. Keep the rejected W9
        // downgrade atomic so the guard, not a partial W10 rollback, is what
        // preserves the original lineage.
        await using (var transaction = await db.Database.BeginTransactionAsync())
        {
            await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>()
                .MigrateAsync("20261019091000_AddReservationDecisions"));
            await transaction.RollbackAsync();
        }
        var original = await db.ReservationHistory.AsNoTracking().SingleAsync();
        Assert.Equal(4, original.MatchingRound); Assert.Equal("original", original.CorrelationId);
        Assert.Equal("reserve-command", original.CausationId);
    }
}
