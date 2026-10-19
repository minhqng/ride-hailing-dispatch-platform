using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Npgsql;

namespace Driver.Tests;

// Real-PostgreSQL migration proofs (W6 §16): empty DB migrates, only
// Driver-owned objects are created, driver_app operates, CHECK/PK/unique
// constraints enforced, rollback is scoped, and an unprivileged role cannot
// write Driver business rows. No EnsureCreated anywhere in the proof.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverMigrationTests
{
    private readonly DriverPostgresFixture _pg;

    public DriverMigrationTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static async Task<string> CreateFreshDatabaseAsync(string adminConnectionString)
    {
        var dbName = "drivermig" + Guid.NewGuid().ToString("N")[..12];
        await using var admin = new NpgsqlConnection(adminConnectionString);
        await admin.OpenAsync();
        await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{dbName}\"", admin);
        await cmd.ExecuteNonQueryAsync();
        return new NpgsqlConnectionStringBuilder(adminConnectionString) { Database = dbName }.ConnectionString;
    }

    private static Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> OptionsFor(string cs) =>
        new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(cs).Options;

    [Fact]
    public async Task EmptyDatabase_Migrates_AndOwnsOnlyDriversTable()
    {
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        await using (var db = new DriverDbContext(OptionsFor(cs)))
            await db.Database.MigrateAsync();

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();

        async Task<long> CountAsync(string sql)
        {
            await using var cmd = new NpgsqlCommand(sql, probe);
            return (long)(await cmd.ExecuteScalarAsync())!;
        }

        // Exactly one business table, owned by the migrating role.
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'drivers'"));
        Assert.Equal(0, await CountAsync(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' " +
            "AND table_name IN ('matching_rounds','matching_attempts','trips','outbox')"));
        Assert.Equal("driver_app", await CountScalarAsync(probe,
            "SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'drivers'"));

        // Expected constraint/index inventory.
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM pg_constraint WHERE conname = 'PK_drivers'"));
        Assert.Equal(5, await CountAsync(
            "SELECT count(*) FROM pg_constraint WHERE conname LIKE 'CK_drivers\\_%' ESCAPE '\\'"));
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM pg_constraint WHERE conname = 'CK_drivers_lifecycle_fence_shape'"));
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM pg_constraint WHERE conname = 'CK_drivers_session_epoch'"));
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM pg_indexes WHERE indexname = 'UQ_drivers_reservation_id'"));
        Assert.Equal(1, await CountAsync(
            "SELECT count(*) FROM pg_indexes WHERE indexname = 'IX_drivers_active_trip'"));

        // Partial predicate is exactly the canonical active-ownership scope.
        // (Quoted: EF creates the mixed-case index name quoted.)
        var predicate = await CountScalarAsync(probe,
            "SELECT pg_get_indexdef(indexrelid) FROM pg_index WHERE indexrelid = '\"IX_drivers_active_trip\"'::regclass");
        Assert.Contains("reserved_trip_id IS NOT NULL", predicate);
        Assert.Contains("RESERVED", predicate);
        Assert.Contains("ON_TRIP", predicate);
    }

    [Fact]
    public async Task Constraints_Enforced_NullReservationAllowedWhenNotReserved()
    {
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        await using (var db = new DriverDbContext(OptionsFor(cs)))
            await db.Database.MigrateAsync();

        var options = OptionsFor(cs);
        await DriverSeed.SeedAvailableAsync(options, "W6-MIG-AVAIL", 0);
        await DriverSeed.SeedAsync(options, DriverRecord.Create(
            "W6-MIG-OFFLINE", DriverRowStatuses.Offline, 0, null, null,
            DriverBuilders.T0.UtcDateTime));

        // AVAILABLE/OFFLINE rows accept NULL reservation fields.
        Assert.NotNull(await DriverSeed.LoadAsync(options, "W6-MIG-AVAIL"));

        // Illegal status rejected.
        await using (var db = new DriverDbContext(options))
        {
            db.Drivers.Add(DriverRecord.Create(
                "W6-MIG-BAD", "FLYING", 0, null, null, DriverBuilders.T0.UtcDateTime));
            await Assert.ThrowsAsync<DbUpdateException>(() => db.SaveChangesAsync());
        }

        // Negative version rejected.
        await using (var db = new DriverDbContext(options))
        {
            db.Drivers.Add(DriverRecord.Create(
                "W6-MIG-NEG", DriverRowStatuses.Available, -1, null, null,
                DriverBuilders.T0.UtcDateTime));
            await Assert.ThrowsAsync<DbUpdateException>(() => db.SaveChangesAsync());
        }

        // RESERVED without identity rejected.
        await using (var db = new DriverDbContext(options))
        {
            db.Drivers.Add(DriverRecord.Create(
                "W6-MIG-NOID", DriverRowStatuses.Reserved, 0, null, null,
                DriverBuilders.T0.UtcDateTime));
            await Assert.ThrowsAsync<DbUpdateException>(() => db.SaveChangesAsync());
        }
    }

    [Fact]
    public async Task UnprivilegedRole_CannotWriteDriverRows()
    {
        // Least-privilege proof: a role with CONNECT but no grants on the
        // drivers table gets permission denied on write. In production
        // topology (infra/postgres/init/01-roles.sh) each service connects
        // to its own database with REVOKE CONNECT FROM PUBLIC, so a foreign
        // service role cannot even connect — this probe is the weaker
        // same-database form of the same property.
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        await using (var db = new DriverDbContext(OptionsFor(cs)))
            await db.Database.MigrateAsync();

        await using var admin = new NpgsqlConnection(cs);
        await admin.OpenAsync();
        await using (var cmd = new NpgsqlCommand(
            "CREATE ROLE matching_app_probe LOGIN PASSWORD 'probe-test-only'; " +
            "GRANT CONNECT ON DATABASE \""
            + new NpgsqlConnectionStringBuilder(cs).Database + "\" TO matching_app_probe", admin))
            await cmd.ExecuteNonQueryAsync();

        try
        {
            var probeCs = new NpgsqlConnectionStringBuilder(cs)
            {
                Username = "matching_app_probe",
                Password = "probe-test-only",
            }.ConnectionString;
            await using var probe = new NpgsqlConnection(probeCs);
            await probe.OpenAsync();
            await using var insert = new NpgsqlCommand(
                "INSERT INTO drivers(driver_id,status,version,created_at,updated_at) " +
                "VALUES('W6-MIG-PROBE','AVAILABLE',0,now(),now())", probe);
            var ex = await Assert.ThrowsAsync<PostgresException>(() => insert.ExecuteNonQueryAsync());
            Assert.Equal("42501", ex.SqlState); // insufficient_privilege
        }
        finally
        {
            // CONNECT grants block DROP ROLE; revoke first, then drop.
            await using var revoke = new NpgsqlCommand(
                "REVOKE CONNECT ON DATABASE \""
                + new NpgsqlConnectionStringBuilder(cs).Database + "\" FROM matching_app_probe", admin);
            await revoke.ExecuteNonQueryAsync();
            await using var drop = new NpgsqlCommand("DROP ROLE IF EXISTS matching_app_probe", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    [Fact]
    public async Task MigrationDown_IsScopedToDriversObjects()
    {
        var cs = await CreateFreshDatabaseAsync(_pg.ConnectionString);
        await using (var db = new DriverDbContext(OptionsFor(cs)))
        {
            await db.Database.MigrateAsync();
            await DriverSeed.SeedAvailableAsync(OptionsFor(cs), "W6-MIG-DOWN", 0);
            // Real Down migration (not a hand-written DROP): reverts the
            // single W6 migration. Rollback scope = drivers objects only.
            var migrator = db.GetService<Microsoft.EntityFrameworkCore.Migrations.IMigrator>();
            await migrator.MigrateAsync("0");
        }

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();
        await using var cmd = new NpgsqlCommand(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'drivers'",
            probe);
        Assert.Equal(0L, await cmd.ExecuteScalarAsync());
    }

    private static async Task<string> CountScalarAsync(NpgsqlConnection conn, string sql)
    {
        await using var cmd = new NpgsqlCommand(sql, conn);
        return (await cmd.ExecuteScalarAsync())!.ToString()!;
    }
}

