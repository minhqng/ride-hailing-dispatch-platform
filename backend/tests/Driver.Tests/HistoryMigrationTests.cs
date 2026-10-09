using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Npgsql;

namespace Driver.Tests;

// Real-PostgreSQL migration proofs for W7 Slice 1 (P1/P2, §§13–14): fresh
// W7 migration creates the history table with its full constraint/index
// inventory; a W6 database with an existing active reservation upgrades
// with R/T/version preserved and truthful backfill; Down stays scoped.
[Collection(DriverPostgresCollection.Name)]
public sealed class HistoryMigrationTests
{
    private readonly DriverPostgresFixture _pg;

    public HistoryMigrationTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static async Task<string> CreateFreshDatabaseAsync(string adminConnectionString)
    {
        var dbName = "driverw7mig" + Guid.NewGuid().ToString("N")[..12];
        await using var admin = new NpgsqlConnection(adminConnectionString);
        await admin.OpenAsync();
        await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{dbName}\"", admin);
        await cmd.ExecuteNonQueryAsync();
        return new NpgsqlConnectionStringBuilder(adminConnectionString) { Database = dbName }.ConnectionString;
    }

    private static Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> OptionsFor(string cs) =>
        new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(cs).Options;

    private static async Task<long> CountAsync(NpgsqlConnection probe, string sql)
    {
        await using var cmd = new NpgsqlCommand(sql, probe);
        return (long)(await cmd.ExecuteScalarAsync())!;
    }

    [Fact]
    public async Task FreshDatabase_Migrates_HistoryInventoryExact()
    {
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        await using (var db = new DriverDbContext(OptionsFor(cs)))
            await db.Database.MigrateAsync();

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();

        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'driver_reservation_history'"));
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM pg_constraint WHERE conname = 'PK_driver_reservation_history'"));
        Assert.Equal(3, await CountAsync(probe,
            "SELECT count(*) FROM pg_constraint WHERE conname LIKE 'CK_history\\_%' ESCAPE '\\'"));
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM pg_indexes WHERE indexname = 'IX_driver_reservation_history_driver'"));

        // W6 inventory preserved untouched.
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM pg_constraint WHERE conname = 'PK_drivers'"));
        Assert.Equal(3, await CountAsync(probe,
            "SELECT count(*) FROM pg_constraint WHERE conname LIKE 'CK_drivers\\_%' ESCAPE '\\'"));
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM pg_indexes WHERE indexname = 'UQ_drivers_reservation_id'"));
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM pg_indexes WHERE indexname = 'IX_drivers_active_trip'"));

        // No FK anywhere in the Driver boundary (same-service history table
        // included by design; no cross-service FK by contract).
        Assert.Equal(0, await CountAsync(probe,
            "SELECT count(*) FROM pg_constraint WHERE contype = 'f'"));
    }

    [Fact]
    public async Task W6ActiveReservation_Upgrades_BackfilledReplayReleaseQuery()
    {
        // Simulate the real upgrade path: a W6 database (migrated ONLY to
        // the W6 guard migration) holding an active reservation, then the
        // W7 migration applies on top.
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        var options = OptionsFor(cs);

        await using (var db = new DriverDbContext(options))
        {
            var migrator = db.GetService<Microsoft.EntityFrameworkCore.Migrations.IMigrator>();
            await migrator.MigrateAsync("AddDriverReservationGuard");
        }

        const string driverId = "W7-MIG-UPGRADE";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        var beforeUpgrade = new DateTime(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc);
        await using (var db = new DriverDbContext(options))
        {
            db.Drivers.Add(DriverRecord.Create(
                driverId, DriverRowStatuses.Reserved, 2, r, t, beforeUpgrade));
            await db.SaveChangesAsync();
            // W6 production reserve stamps updated_at at commit; simulate by
            // aligning updated_at with the reserve instant.
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE drivers SET updated_at = {0} WHERE driver_id = {1}",
                beforeUpgrade, driverId);
        }

        // Apply the W7 migration on top of the W6 state.
        await using (var db = new DriverDbContext(options))
            await db.Database.MigrateAsync();

        // Current row unchanged: status, R/T, version preserved.
        await using (var db = new DriverDbContext(options))
        {
            var row = await db.Drivers.AsNoTracking()
                .SingleAsync(d => d.DriverId == driverId);
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(2, row.Version);
            Assert.Equal(r, row.ReservationId);
            Assert.Equal(t, row.ReservedTripId);

            // One corresponding historical record, active, truthfully
            // timestamped (migration-observed updated_at, not invented).
            var history = await db.ReservationHistory.AsNoTracking()
                .SingleAsync(h => h.ReservationId == r);
            Assert.Equal(driverId, history.DriverId);
            Assert.Equal(t, history.TripId);
            Assert.Equal(2, history.VersionAtReserve);
            Assert.Null(history.ReleasedAt);
            Assert.Null(history.ReleaseReason);
            Assert.Equal(beforeUpgrade, history.ReservedAt);
        }

        // Same-R replay succeeds against the upgraded state.
        var reserve = DriverBuilders.Service(options);
        var replay = Assert.IsType<Application.ReserveDriverOutcome.ReplaySuccess>(
            await reserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));
        Assert.Equal(2, replay.Version);

        // Guarded release works and completes the backfilled history.
        var release = DriverBuilders.ReleaseService(options);
        var released = Assert.IsType<Application.ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
        Assert.Equal(3, released.Version);

        // Query recognizes the released reservation.
        var query = DriverBuilders.QueryService(options);
        Assert.IsType<Application.QueryReservationOutcome.HistoricallyReleased>(
            await query.QueryAsync(DriverBuilders.Query(driverId, t, r)));

        // Reusing the released R never resurrects.
        var reuse = await reserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 3));
        var consumed = Assert.IsType<Application.ReserveDriverOutcome.DifferentReservationConflict>(reuse);
        Assert.Equal("already-consumed", consumed.Reason);
    }

    [Fact]
    public async Task W7Down_RemovesOnlyHistoryObjects()
    {
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        var options = OptionsFor(cs);
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.MigrateAsync();
            var migrator = db.GetService<Microsoft.EntityFrameworkCore.Migrations.IMigrator>();
            await migrator.MigrateAsync("AddDriverReservationGuard");
        }

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();
        Assert.Equal(0, await CountAsync(probe,
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'driver_reservation_history'"));
        Assert.Equal(1, await CountAsync(probe,
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'drivers'"));
    }
}
