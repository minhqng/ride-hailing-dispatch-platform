using System.Text.Json;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class ProgressiveMigrationTests(MatchingPostgresFixture pg)
{
    private const string Before = "20261009105641_AddMatchingAttemptExecution";
    private async Task<DbContextOptions<MatchingDbContext>> NewDatabaseAsync(string? target = null)
    {
        var name = "progressive_" + Guid.NewGuid().ToString("N");
        await using var conn = new NpgsqlConnection(pg.ConnectionString);
        await conn.OpenAsync();
        // Identifier generated exclusively by this fixture; no external input.
        await using var create = new NpgsqlCommand($"CREATE DATABASE \"{name}\"", conn);
        await create.ExecuteNonQueryAsync();
        var options = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = name }.ConnectionString).Options;
        await using var db = new MatchingDbContext(options);
        await db.GetService<IMigrator>().MigrateAsync(target);
        return options;
    }

    [Fact]
    public async Task FreshMigrationHasStageReceiptInputOutboxAndRoundWideIndexes()
    {
        var options = await NewDatabaseAsync();
        await using var db = new MatchingDbContext(options);
        Assert.False(db.Database.HasPendingModelChanges());
        Assert.Empty(await db.MatchingStages.ToListAsync());
        Assert.Empty(await db.MatchingInputs.ToListAsync());
        Assert.Empty(await db.MatchingReceipts.ToListAsync());
        Assert.Empty(await db.MatchingOutbox.ToListAsync());
        var indexes = await db.Database.SqlQueryRaw<string>("SELECT indexdef AS \"Value\" FROM pg_indexes WHERE tablename = 'matching_attempts'").ToListAsync();
        var active = Assert.Single(indexes, x => x.Contains(MatchingDbContext.RoundClaimIndexName));
        Assert.Contains("UNIQUE", active);
        Assert.Contains("UNKNOWN", active);
        Assert.Contains("RESERVED", active);
        Assert.Contains("IN_FLIGHT", active);
        Assert.DoesNotContain("stage_no", active);
        Assert.Contains(indexes, x => x.Contains("UX_matching_attempts_round_driver") && x.Contains("UNIQUE"));
        Assert.Contains(indexes, x => x.Contains(MatchingDbContext.ReservationUniqueName) && x.Contains("UNIQUE"));
        // Guard permits a downgrade only while there is no progressive evidence.
        await db.GetService<IMigrator>().MigrateAsync(Before);
        await db.Database.MigrateAsync();
        Assert.False(db.Database.HasPendingModelChanges());
    }

    [Fact]
    public async Task PopulatedLegacyUnknownAndReservedUpgradeWithoutIdentityOrSnapshotChanges()
    {
        var options = await NewDatabaseAsync(Before);
        var trip = Guid.NewGuid();
        var reservations = new[] { Guid.NewGuid(), Guid.NewGuid() };
        var snapshots = new List<string>();
        var now = Slice2Builders.T0.UtcDateTime;
        await using (var db = new MatchingDbContext(options))
        {
            for (int round = 0; round < 2; round++)
            {
                var driver = "legacy-" + round;
                var snapshot = JsonSerializer.Serialize(new
                {
                    TripId = trip, MatchingRound = round, RankingConfigVersion = "v1", EvaluatedAt = now,
                    RadiusMeters = 2000, CandidateBudget = 20, FreshnessThresholdSeconds = 60,
                    RequiredCapability = (string?)null,
                    Candidates = new[] { new { Ordinal = 0, DriverId = driver, DistanceMeters = 100,
                        ObservedDriverVersion = 7, LocationCapturedAt = now, Capability = (string?)null } }
                });
                await db.Database.ExecuteSqlInterpolatedAsync($"""
                    INSERT INTO matching_rounds (trip_id, matching_round, status, ranking_config_version, evaluated_at,
                        radius_meters, candidate_budget, freshness_threshold_seconds, snapshot, created_at, updated_at)
                    VALUES ({trip}, {round}, 'PROCESSING', 'v1', {now}, 2000, 20, 60, CAST({snapshot} AS jsonb), {now}, {now})
                    """);
                var state = round == 0 ? "UNKNOWN" : "RESERVED";
                await db.Database.ExecuteSqlInterpolatedAsync($"""
                    INSERT INTO matching_attempts (trip_id, matching_round, ordinal, driver_id, reservation_id,
                        observed_driver_version, status, created_at, updated_at)
                    VALUES ({trip}, {round}, 0, {driver}, {reservations[round]}, 7, {state}, {now}, {now})
                    """);
            }
            snapshots = await db.Database.SqlQueryRaw<string>("SELECT snapshot::text AS \"Value\" FROM matching_rounds ORDER BY matching_round").ToListAsync();
            await db.Database.MigrateAsync();
        }
        await using var upgraded = new MatchingDbContext(options);
        var rounds = await upgraded.MatchingRounds.OrderBy(x => x.MatchingRound).ToListAsync();
        Assert.Equal(snapshots, rounds.Select(x => x.SnapshotJson));
        Assert.All(rounds, x => { Assert.False(x.Progressive); Assert.Equal(-1, x.CurrentStage); Assert.Equal(0, x.WorkflowRevision); });
        var attempts = await upgraded.MatchingAttempts.OrderBy(x => x.MatchingRound).ToListAsync();
        Assert.Equal(reservations, attempts.Select(x => x.ReservationId));
        Assert.Equal(new[] { "UNKNOWN", "RESERVED" }, attempts.Select(x => x.Status));
        Assert.All(attempts, a => { Assert.Equal(0, a.Ordinal); Assert.Equal(7, a.ObservedDriverVersion); Assert.Equal(0, a.StageNo); });
        Assert.Empty(await upgraded.MatchingStages.ToListAsync());
        Assert.Empty(await upgraded.MatchingInputs.ToListAsync());
        for (var round = 0; round < 2; round++)
        {
            var replay = await new MatchingRoundService(options, new NoDiscovery(), MatchingPolicy.Default, TimeProvider.System)
                .GetOrCreateAsync(trip, round, 0, 0);
            Assert.Equal(reservations[round], Assert.Single(Assert.IsType<MatchingRoundOutcome.CanonicalRound>(replay).Attempts).ReservationId);
            var envelope = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1, now, "c", "cause", trip.ToString(), 10, new(trip, round, 0, 0));
            Assert.Equal(IntakeKind.Conflict, (await new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, TimeProvider.System).AcceptAsync(envelope)).Kind);
        }
        // Real W7 recovery remains usable after migration.
        Assert.IsType<MatchingAttemptInspectOutcome.Found>(await new MatchingAttemptClaimService(options, TimeProvider.System).InspectAttemptAsync(trip, 0, 0));
    }

    [Fact]
    public async Task DowngradeRefusesEvenAcceptedButNotStartedProgressiveInput()
    {
        var options = await NewDatabaseAsync();
        var trip = Guid.NewGuid();
        var m = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1, Slice2Builders.T0,
            "correlation", "cause", trip.ToString(), 9, new(trip, 0, 0, 0));
        Assert.True((await new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, TimeProvider.System).AcceptAsync(m)).AckEligible);
        await using var db = new MatchingDbContext(options);
        var error = await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>().MigrateAsync(Before));
        Assert.Contains("Progressive matching evidence exists", error.MessageText);
        Assert.Single(await db.MatchingInputs.ToListAsync());
        Assert.Single(await db.MatchingReceipts.ToListAsync());
    }

    [Fact]
    public async Task ContradictoryLegacyDuplicateDriverFailsUpgradeWithoutDeletingRows()
    {
        var options = await NewDatabaseAsync(Before);
        var trip = Guid.NewGuid();
        var now = Slice2Builders.T0.UtcDateTime;
        await using var db = new MatchingDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO matching_rounds (trip_id, matching_round, status, ranking_config_version, evaluated_at,
                radius_meters, candidate_budget, freshness_threshold_seconds, snapshot, created_at, updated_at)
            VALUES ({trip}, 0, 'PROCESSING', 'v1', {now}, 2000, 20, 60, CAST({"{}"} AS jsonb), {now}, {now})
            """);
        for (int ordinal = 0; ordinal < 2; ordinal++)
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO matching_attempts (trip_id, matching_round, ordinal, driver_id, reservation_id,
                    observed_driver_version, status, created_at, updated_at)
                VALUES ({trip}, 0, {ordinal}, 'contradictory', {Guid.NewGuid()}, 7, 'READY', {now}, {now})
                """);
        var original = await CaptureLegacyAsync(options);
        var error = await Assert.ThrowsAsync<PostgresException>(() => db.Database.MigrateAsync());
        Assert.Equal(PostgresErrorCodes.UniqueViolation, error.SqlState);
        Assert.Equal("UX_matching_attempts_round_driver", error.ConstraintName);
        Assert.Equal(2, await db.Database.SqlQueryRaw<int>("SELECT count(*)::int AS \"Value\" FROM matching_attempts").SingleAsync());
        // A new connection observes the committed rollback, including schema
        // and EF history, not just the context that saw the exception.
        var rolledBack = await CaptureLegacyAsync(options);
        AssertLegacyEqual(original, rolledBack);
        Assert.DoesNotContain(rolledBack.History, x => x.Contains("AddProgressiveMatching", StringComparison.Ordinal));
        Assert.DoesNotContain(rolledBack.Tables, x => x is "matching_inputs" or "matching_stages" or "matching_outbox" or "matching_receipts");
        await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE matching_attempts SET driver_id = 'corrected-fixture-driver' WHERE trip_id = {trip} AND matching_round = 0 AND ordinal = 1");
        var correctedBaseline = await CaptureLegacyAsync(options);
        await db.Database.MigrateAsync();
        var corrected = await db.MatchingAttempts.OrderBy(x => x.Ordinal).AsNoTracking().ToListAsync();
        Assert.Equal(new[] { 0, 1 }, corrected.Select(x => x.Ordinal));
        Assert.All(corrected, x => Assert.Equal(7, x.ObservedDriverVersion));
        var correctedState = await CaptureLegacyAsync(options);
        Assert.Equal(original.Rounds, correctedState.Rounds);
        Assert.Equal(correctedBaseline.Attempts, correctedState.Attempts);
        Assert.Contains(correctedState.History, x => x.Contains("AddProgressiveMatching", StringComparison.Ordinal));
        Assert.Contains(correctedState.Indexes, x => x.Contains("UX_matching_attempts_round_driver", StringComparison.Ordinal));
    }

    [Fact]
    public async Task PopulatedLegacyDownAndUpPreservesDataAndCatalog()
    {
        var options = await NewDatabaseAsync(Before);
        var trip = Guid.NewGuid();
        var now = Slice2Builders.T0.UtcDateTime;
        await using (var db = new MatchingDbContext(options))
        {
            for (var round = 0; round < 2; round++)
            {
                var driver = "roundtrip-legacy-" + round;
                var snapshot = JsonSerializer.Serialize(new { TripId = trip, MatchingRound = round,
                    RankingConfigVersion = "v1", EvaluatedAt = now, RadiusMeters = 2000,
                    CandidateBudget = 20, FreshnessThresholdSeconds = 60, RequiredCapability = (string?)null,
                    Candidates = new[] { new { Ordinal = 0, DriverId = driver, DistanceMeters = 100,
                        ObservedDriverVersion = 7, LocationCapturedAt = now, Capability = (string?)null } } });
                var state = round == 0 ? "UNKNOWN" : "RESERVED";
                var reservation = Guid.NewGuid();
                await db.Database.ExecuteSqlInterpolatedAsync($"""
                    INSERT INTO matching_rounds (trip_id, matching_round, status, ranking_config_version, evaluated_at,
                        radius_meters, candidate_budget, freshness_threshold_seconds, snapshot, created_at, updated_at)
                    VALUES ({trip}, {round}, 'PROCESSING', 'v1', {now}, 2000, 20, 60, CAST({snapshot} AS jsonb), {now}, {now})
                    """);
                await db.Database.ExecuteSqlInterpolatedAsync($"""
                    INSERT INTO matching_attempts (trip_id, matching_round, ordinal, driver_id, reservation_id,
                        observed_driver_version, status, created_at, updated_at)
                    VALUES ({trip}, {round}, 0, {driver}, {reservation}, 7, {state}, {now}, {now})
                    """);
            }
        }
        var original = await CaptureLegacyAsync(options);
        Assert.Equal(2, original.Rounds.Length);
        Assert.Equal(2, original.Attempts.Length);
        await using (var upgraded = new MatchingDbContext(options))
        {
            await upgraded.Database.MigrateAsync();
            var afterUp = await CaptureLegacyAsync(options);
            Assert.Equal(original.Rounds, afterUp.Rounds);
            Assert.Equal(original.Attempts, afterUp.Attempts);
            Assert.Empty(await upgraded.MatchingInputs.ToListAsync());
            Assert.Empty(await upgraded.MatchingStages.ToListAsync());
            await upgraded.GetService<IMigrator>().MigrateAsync(Before);
        }
        AssertLegacyEqual(original, await CaptureLegacyAsync(options));
        await using (var reapplied = new MatchingDbContext(options))
        {
            await reapplied.Database.MigrateAsync();
            var afterReapply = await CaptureLegacyAsync(options);
            Assert.Equal(original.Rounds, afterReapply.Rounds);
            Assert.Equal(original.Attempts, afterReapply.Attempts);
            Assert.Equal(new[] { "UNKNOWN", "RESERVED" }, await reapplied.MatchingAttempts.OrderBy(x => x.MatchingRound).Select(x => x.Status).ToArrayAsync());
            Assert.All(await reapplied.MatchingRounds.ToListAsync(), x => Assert.False(x.Progressive));
            Assert.False(reapplied.Database.HasPendingModelChanges());
        }
    }

    private sealed record LegacyState(string[] Rounds, string[] Attempts, string[] Tables, string[] Columns,
        string[] Constraints, string[] Indexes, string[] History);

    private static async Task<LegacyState> CaptureLegacyAsync(DbContextOptions<MatchingDbContext> options)
    {
        await using var db = new MatchingDbContext(options);
        await using var connection = new NpgsqlConnection(db.Database.GetConnectionString());
        await connection.OpenAsync();
        async Task<string[]> Read(string sql)
        {
            await using var command = new NpgsqlCommand(sql, connection);
            await using var reader = await command.ExecuteReaderAsync();
            var values = new List<string>();
            while (await reader.ReadAsync()) values.Add(reader.GetString(0));
            return values.ToArray();
        }
        return new(
            await Read("SELECT jsonb_build_array(trip_id,matching_round,status,ranking_config_version,evaluated_at,radius_meters,candidate_budget,freshness_threshold_seconds,required_capability,snapshot,created_at,updated_at)::text FROM matching_rounds ORDER BY trip_id,matching_round"),
            await Read("SELECT jsonb_build_array(trip_id,matching_round,ordinal,driver_id,reservation_id,observed_driver_version,status,created_at,updated_at)::text FROM matching_attempts ORDER BY trip_id,matching_round,ordinal"),
            await Read("SELECT table_name::text FROM information_schema.tables WHERE table_schema='public' ORDER BY table_name"),
            await Read("SELECT jsonb_build_array(c.relname,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,pg_get_expr(d.adbin,d.adrelid))::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace JOIN pg_attribute a ON a.attrelid=c.oid LEFT JOIN pg_attrdef d ON d.adrelid=c.oid AND d.adnum=a.attnum WHERE n.nspname='public' AND c.relkind='r' AND a.attnum>0 AND NOT a.attisdropped ORDER BY c.relname,a.attname"),
            await Read("SELECT jsonb_build_array(c.conrelid::regclass::text,c.conname,c.contype,c.condeferrable,c.condeferred,pg_get_constraintdef(c.oid))::text FROM pg_constraint c JOIN pg_namespace n ON n.oid=c.connamespace WHERE n.nspname='public' ORDER BY c.conrelid::regclass::text,c.conname"),
            await Read("SELECT indexdef FROM pg_indexes WHERE schemaname='public' ORDER BY tablename,indexname"),
            await Read("SELECT jsonb_build_array(\"MigrationId\",\"ProductVersion\")::text FROM \"__EFMigrationsHistory\" ORDER BY \"MigrationId\""));
    }

    private static void AssertLegacyEqual(LegacyState expected, LegacyState actual)
    {
        Assert.Equal(expected.Rounds, actual.Rounds);
        Assert.Equal(expected.Attempts, actual.Attempts);
        Assert.Equal(expected.Tables, actual.Tables);
        Assert.Equal(expected.Columns, actual.Columns);
        Assert.Equal(expected.Constraints, actual.Constraints);
        Assert.Equal(expected.Indexes, actual.Indexes);
        Assert.Equal(expected.History, actual.History);
    }

    private sealed class NoDiscovery : Matching.Infrastructure.ICandidateDiscoverySource
    {
        public Task<Matching.Infrastructure.DiscoveryOutcome> DiscoverAsync(double lat, double lon, MatchingPolicy p, DateTime time, CancellationToken ct = default) =>
            throw new InvalidOperationException("Legacy snapshot must never be reranked.");
    }
}
