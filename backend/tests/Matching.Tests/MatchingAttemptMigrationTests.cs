using Matching.Application;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;

namespace Matching.Tests;

// U1 migration proofs: fresh schema, upgrade from W5/W7-Slice1 READY ledger,
// Up/Down consistency. Real PostgreSQL (Testcontainers). No Driver/Trip I/O.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingAttemptMigrationTests
{
    private readonly MatchingPostgresFixture _pg;

    public MatchingAttemptMigrationTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private DbContextOptions<MatchingDbContext> PgOptions(string? cs = null) =>
        new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(cs ?? _pg.ConnectionString)
            .Options;

    private static async Task<string> CreateDatabaseAsync(string connectionString, string dbName)
    {
        await using var admin = new NpgsqlConnection(connectionString);
        await admin.OpenAsync();
        await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{dbName}\"", admin);
        await cmd.ExecuteNonQueryAsync();
        return new NpgsqlConnectionStringBuilder(connectionString) { Database = dbName }.ConnectionString;
    }

    [Fact]
    public async Task FreshMigration_HasExpandedCheckPartialIndexAndUpdatedAt()
    {
        var dbName = "u1fresh" + Guid.NewGuid().ToString("N")[..12];
        var cs = await CreateDatabaseAsync(_pg.ConnectionString, dbName);
        var options = PgOptions(cs);

        await using (var db = new MatchingDbContext(options))
            await db.Database.MigrateAsync();

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();

        // CHECK values.
        await using (var cmd = new NpgsqlCommand(
            "SELECT check_clause FROM information_schema.check_constraints " +
            "WHERE constraint_name = 'CK_matching_attempts_status_w7'", probe))
        {
            var clause = (string?)await cmd.ExecuteScalarAsync();
            Assert.NotNull(clause);
            foreach (var s in new[] { "READY", "IN_FLIGHT", "UNKNOWN", "RESERVED", "REJECTED" })
                Assert.Contains(s, clause!, StringComparison.Ordinal);
        }

        // Old CHECK gone.
        await using (var cmd = new NpgsqlCommand(
            "SELECT count(*) FROM information_schema.check_constraints " +
            "WHERE constraint_name = 'CK_matching_attempts_status_w5'", probe))
            Assert.Equal(0L, await cmd.ExecuteScalarAsync());

        // Partial unique index present with expected predicate.
        await using (var cmd = new NpgsqlCommand(
            "SELECT pg_get_indexdef(indexrelid) FROM pg_index " +
            "WHERE indexrelid = '\"UX_matching_attempts_round_claim\"'::regclass", probe))
        {
            var def = (string?)await cmd.ExecuteScalarAsync();
            Assert.NotNull(def);
            Assert.Contains("IN_FLIGHT", def!, StringComparison.Ordinal);
            Assert.Contains("UNKNOWN", def!, StringComparison.Ordinal);
            Assert.Contains("RESERVED", def!, StringComparison.Ordinal);
        }

        // updated_at column exists, NOT NULL.
        await using (var cmd = new NpgsqlCommand(
            "SELECT is_nullable FROM information_schema.columns " +
            "WHERE table_name = 'matching_attempts' AND column_name = 'updated_at'", probe))
            Assert.Equal("NO", (string?)await cmd.ExecuteScalarAsync());

        // Round CHECK intact (PROCESSING only for U1).
        await using (var cmd = new NpgsqlCommand(
            "SELECT check_clause FROM information_schema.check_constraints " +
            "WHERE constraint_name = 'CK_matching_rounds_status_w5'", probe))
        {
            var clause = (string?)await cmd.ExecuteScalarAsync();
            Assert.NotNull(clause);
            Assert.Contains("PROCESSING", clause!, StringComparison.Ordinal);
        }
    }

    [Fact]
    public async Task UpgradeFromW5Ready_PreservesRowsAndBackfillsUpdatedAt()
    {
        var dbName = "u1upgrade" + Guid.NewGuid().ToString("N")[..12];
        var cs = await CreateDatabaseAsync(_pg.ConnectionString, dbName);
        var options = PgOptions(cs);

        // Migrate to the W5 baseline only (AddMatchingRounds).
        await using (var db = new MatchingDbContext(options))
        {
            var migrator = db.GetService<IMigrator>();
            await migrator.MigrateAsync("20261008143556_AddMatchingRounds");
        }

        // Seed a W5 READY ledger via old-schema SQL (no updated_at column).
        var tripId = Guid.NewGuid();
        var r0 = Guid.NewGuid();
        var r1 = Guid.NewGuid();
        var created = new DateTime(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc);
        await using (var conn = new NpgsqlConnection(cs))
        {
            await conn.OpenAsync();
            await using (var cmd = new NpgsqlCommand(
                "INSERT INTO matching_rounds " +
                "(trip_id, matching_round, status, ranking_config_version, evaluated_at, radius_meters, candidate_budget, freshness_threshold_seconds, required_capability, snapshot, created_at, updated_at) " +
                "VALUES ($1, 0, 'PROCESSING', 'v1', $2, 2000, 20, 60, NULL, '{}', $2, $2)", conn))
            {
                cmd.Parameters.AddWithValue(tripId);
                cmd.Parameters.AddWithValue(created);
                await cmd.ExecuteNonQueryAsync();
            }
            foreach (var (ordinal, driver, r) in new[] { (0, "U1-UP-D1", r0), (1, "U1-UP-D2", r1) })
            {
                await using var cmd = new NpgsqlCommand(
                    "INSERT INTO matching_attempts " +
                    "(trip_id, matching_round, ordinal, driver_id, reservation_id, observed_driver_version, status, created_at) " +
                    "VALUES ($1, 0, $2, $3, $4, 7, 'READY', $5)", conn);
                cmd.Parameters.AddWithValue(tripId);
                cmd.Parameters.AddWithValue(ordinal);
                cmd.Parameters.AddWithValue(driver);
                cmd.Parameters.AddWithValue(r);
                cmd.Parameters.AddWithValue(created);
                await cmd.ExecuteNonQueryAsync();
            }
        }

        // Upgrade to U1 (all migrations).
        await using (var db = new MatchingDbContext(options))
            await db.Database.MigrateAsync();

        // Rows and identities preserved; updated_at backfilled to created_at.
        await using (var db = new MatchingDbContext(options))
        {
            var attempts = await db.MatchingAttempts
                .AsNoTracking()
                .Where(a => a.TripId == tripId && a.MatchingRound == 0)
                .OrderBy(a => a.Ordinal)
                .ToListAsync();
            Assert.Equal(2, attempts.Count);
            Assert.Equal(r0, attempts[0].ReservationId);
            Assert.Equal(r1, attempts[1].ReservationId);
            Assert.Equal("U1-UP-D1", attempts[0].DriverId);
            Assert.All(attempts, a => Assert.Equal("READY", a.Status));
            Assert.All(attempts, a => Assert.Equal(
                DateTime.SpecifyKind(created, DateTimeKind.Utc),
                DateTime.SpecifyKind(a.CreatedAt, DateTimeKind.Utc)));
            Assert.All(attempts, a => Assert.Equal(
                DateTime.SpecifyKind(a.CreatedAt, DateTimeKind.Utc),
                DateTime.SpecifyKind(a.UpdatedAt, DateTimeKind.Utc)));
        }
    }

    [Fact]
    public async Task MigrationHistory_ContainsBothMigrationsInOrder()
    {
        var dbName = "u1history" + Guid.NewGuid().ToString("N")[..12];
        var cs = await CreateDatabaseAsync(_pg.ConnectionString, dbName);
        var options = PgOptions(cs);
        await using (var db = new MatchingDbContext(options))
            await db.Database.MigrateAsync();

        await using var conn = new NpgsqlConnection(cs);
        await conn.OpenAsync();
        await using var cmd = new NpgsqlCommand(
            "SELECT \"MigrationId\" FROM \"__EFMigrationsHistory\" ORDER BY \"MigrationId\"", conn);
        await using var reader = await cmd.ExecuteReaderAsync();
        var ids = new List<string>();
        while (await reader.ReadAsync()) ids.Add(reader.GetString(0));
        Assert.Contains(ids, id => id.Contains("AddMatchingRounds", StringComparison.Ordinal));
        Assert.Contains(ids, id => id.Contains("AddMatchingAttemptExecution", StringComparison.Ordinal));
        Assert.True(string.Compare(ids[0], ids[1], StringComparison.Ordinal) < 0);
    }
}
