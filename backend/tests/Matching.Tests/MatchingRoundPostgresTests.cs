using System.Globalization;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using StackExchange.Redis;
using Testcontainers.Redis;

namespace Matching.Tests;

// Slice-2 PostgreSQL proofs P1–P9 + P12–P14 against real PostgreSQL
// (Testcontainers): fresh migration, persist/reload, sequential replay,
// mutation/policy/clock stability, empty/incomplete/dependency semantics,
// narrow unique-violation handling, atomicity, explicit ordinal ordering.
// Concurrency convergence lives in MatchingRoundConcurrencyTests.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingRoundPostgresTests
{
    private const double PickupLat = 10.7620;
    private const double PickupLon = 106.6820;

    private static double MetersNorth(double meters) => PickupLat + meters / 111320.0;

    private readonly MatchingPostgresFixture _pg;

    public MatchingRoundPostgresTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private DbContextOptions<MatchingDbContext> PgOptions(string? connectionString = null) =>
        new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(connectionString ?? _pg.ConnectionString)
            .Options;

    private static MatchingRoundService Service(
        DbContextOptions<MatchingDbContext> options,
        ICandidateDiscoverySource discovery,
        ManualTimeProvider? clock = null,
        MatchingPolicy? policy = null,
        Func<Guid>? reservationIds = null) => new(
            options,
            discovery,
            policy ?? Slice2Builders.Policy(),
            clock ?? new ManualTimeProvider(Slice2Builders.T0),
            reservationIds);

    private async Task<(int Rounds, int Attempts)> CountsAsync(Guid tripId, int round)
    {
        await using var db = new MatchingDbContext(PgOptions());
        var rounds = await db.MatchingRounds.CountAsync(r => r.TripId == tripId && r.MatchingRound == round);
        var attempts = await db.MatchingAttempts.CountAsync(a => a.TripId == tripId && a.MatchingRound == round);
        return (rounds, attempts);
    }

    private static MatchingRoundOutcome.CanonicalRound RequireCanonical(MatchingRoundOutcome outcome) =>
        Assert.IsType<MatchingRoundOutcome.CanonicalRound>(outcome);

    private static void AssertCanonicalEqual(
        MatchingRoundOutcome.CanonicalRound expected,
        MatchingRoundOutcome.CanonicalRound actual)
    {
        Assert.Equal(expected.TripId, actual.TripId);
        Assert.Equal(expected.MatchingRound, actual.MatchingRound);
        Assert.Equal(expected.Status, actual.Status);
        Assert.Equal(expected.RankingConfigVersion, actual.RankingConfigVersion);
        Assert.Equal(expected.EvaluatedAtUtc, actual.EvaluatedAtUtc);
        Assert.Equal(expected.RadiusMeters, actual.RadiusMeters);
        Assert.Equal(expected.CandidateBudget, actual.CandidateBudget);
        Assert.Equal(expected.FreshnessThresholdSeconds, actual.FreshnessThresholdSeconds);
        Assert.Equal(expected.RequiredCapability, actual.RequiredCapability);
        Assert.Equal(expected.Attempts, actual.Attempts);
    }

    [Fact]
    public async Task P1_FreshMigration_FromPreSlice2EmptyState_AppliesAndRoundtrips()
    {
        // Pre-Slice2 Matching schema is "no tables" (Slice 1 had no
        // persistence): prove the empty state, apply all Matching migrations,
        // then persist + reload in a NEW DbContext.
        var dbName = "slice2fresh" + Guid.NewGuid().ToString("N")[..12];
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{dbName}\"", admin);
            await cmd.ExecuteNonQueryAsync();
        }

        var builder = new NpgsqlConnectionStringBuilder(_pg.ConnectionString) { Database = dbName };
        var options = PgOptions(builder.ConnectionString);

        await using (var probe = new MatchingDbContext(options))
        {
            var preExists = await probe.Database.SqlQueryRaw<int>(
                "SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name IN ('matching_rounds','matching_attempts')")
                .AnyAsync();
            Assert.False(preExists);
        }

        await using (var db = new MatchingDbContext(options))
        {
            // Real migrations, not EnsureCreated.
            await db.Database.MigrateAsync();
        }

        await using (var db = new MatchingDbContext(options))
        {
            var tables = await db.Database.SqlQueryRaw<string>(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_name IN ('matching_rounds','matching_attempts') ORDER BY table_name")
                .ToListAsync();
            Assert.Equal(new[] { "matching_attempts", "matching_rounds" }, tables);
        }

        // Model isolation: the Matching context owns only Matching tables.
        await using (var db = new MatchingDbContext(options))
        {
            var tables = db.Model.GetEntityTypes()
                .Select(e => e.GetTableName())
                .OfType<string>()
                .Distinct(StringComparer.Ordinal)
                .OrderBy(t => t, StringComparer.Ordinal)
                .ToList();
            Assert.Equal(["matching_attempts", "matching_cancellations", "matching_inputs", "matching_outbox", "matching_receipts", "matching_rounds", "matching_stages"], tables);
        }

        var tripId = Guid.NewGuid();
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        var svc = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates: Slice2Builders.Raw("W5-P1-D1", 100))), clock);
        var created = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Single(created.Attempts);

        await using (var fresh = new MatchingDbContext(options))
        {
            var round = await fresh.MatchingRounds
                .AsNoTracking()
                .SingleAsync(r => r.TripId == tripId && r.MatchingRound == 0);
            var attempts = await fresh.MatchingAttempts
                .AsNoTracking()
                .Where(a => a.TripId == tripId && a.MatchingRound == 0)
                .OrderBy(a => a.Ordinal)
                .ToListAsync();
            Assert.Equal(created.EvaluatedAtUtc, DateTime.SpecifyKind(round.EvaluatedAt, DateTimeKind.Utc));
            var single = Assert.Single(attempts);
            Assert.Equal(created.Attempts[0].ReservationId, single.ReservationId);
            Assert.Equal("W5-P1-D1", single.DriverId);
        }
    }

    [Fact]
    public async Task P2_PersistRoundAndAttempts_AtomicGraphWithStableIdentities()
    {
        var tripId = Guid.NewGuid();
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates:
            [
                Slice2Builders.Raw("W5-P2-D2", 200),
                Slice2Builders.Raw("W5-P2-D1", 100),
            ]));
        var svc = Service(PgOptions(), stub);

        var canonical = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        // Distance ASC, then driverId ordinal: D1 before D2.
        Assert.Equal("PROCESSING", canonical.Status);
        Assert.Equal(MatchingPolicy.SupportedVersion, canonical.RankingConfigVersion);
        Assert.Equal(Slice2Builders.T0.UtcDateTime, canonical.EvaluatedAtUtc);
        Assert.Equal(new[] { "W5-P2-D1", "W5-P2-D2" }, canonical.Attempts.Select(a => a.DriverId).ToArray());
        Assert.Equal(new[] { 0, 1 }, canonical.Attempts.Select(a => a.Ordinal).ToArray());
        Assert.Equal(2, canonical.Attempts.Select(a => a.ReservationId).Distinct().Count());
        Assert.All(canonical.Attempts, a => Assert.NotEqual(Guid.Empty, a.ReservationId));
        Assert.All(canonical.Attempts, a => Assert.Equal(7, a.ObservedDriverVersion));

        var counts = await CountsAsync(tripId, 0);
        Assert.Equal((1, 2), counts);
    }

    [Fact]
    public async Task P4_SequentialReplay_DoesZeroRediscoveryAndKeepsIdentities()
    {
        var tripId = Guid.NewGuid();
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-P4-D1", 100)));
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        var svc = Service(PgOptions(), stub, clock);

        var first = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        var second = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        AssertCanonicalEqual(first, second);
        // Fast replay path: no Redis rediscovery, no clock re-read.
        Assert.Equal(1, stub.CallCount);
        Assert.Equal(1, clock.UtcNowCalls);

        var counts = await CountsAsync(tripId, 0);
        Assert.Equal((1, 1), counts);
    }

    [Fact]
    public async Task P6_PolicyAndClockChanged_ReplayLoadsFrozenResult()
    {
        var tripId = Guid.NewGuid();
        var policyX = Slice2Builders.Policy() with { RadiusMeters = 2000, CandidateBudget = 20 };
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        var svcX = Service(
            PgOptions(),
            StubDiscoverySource.Fixed(Slice2Builders.Discovered(
                candidates: Slice2Builders.Raw("W5-P6-D1", 100))),
            clock,
            policyX);

        var first = RequireCanonical(await svcX.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        // Policy Y + advanced clock: replay must still load the X-derived
        // persisted result without rediscovery.
        clock.Advance(TimeSpan.FromHours(1));
        var policyY = Slice2Builders.Policy() with { RadiusMeters = 5000, CandidateBudget = 5 };
        var stubY = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-P6-D9", 50)));
        var svcY = Service(PgOptions(), stubY, clock, policyY);

        var replay = RequireCanonical(await svcY.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        AssertCanonicalEqual(first, replay);
        Assert.Equal(Slice2Builders.T0.UtcDateTime, replay.EvaluatedAtUtc);
        Assert.Equal(2000, replay.RadiusMeters);
        Assert.Equal(0, stubY.CallCount);
    }

    [Fact]
    public async Task P5_RedisMutated_ReplayKeepsFrozenViewA()
    {
        var tripId = Guid.NewGuid();
        await using var redis = new RedisBuilder("redis:8.10.2").Build();
        await redis.StartAsync();
        var endpoint = redis.GetConnectionString();
        using var mux = await ConnectionMultiplexer.ConnectAsync($"{endpoint},allowAdmin=true");
        var db = mux.GetDatabase();

        async Task SeedAsync(string driverId, double lat, double lon)
        {
            await db.GeoAddAsync("driver:candidates", lon, lat, driverId);
            await db.HashSetAsync($"driver:projection:{driverId}", new HashEntry[]
            {
                new("derivedStatus", "AVAILABLE"),
                new("aggregateVersion", "7"),
                new("capturedAt", Slice2Builders.T0.UtcDateTime.AddSeconds(-10).ToString("o", CultureInfo.InvariantCulture)),
                new("deviceSessionId", "sess-1"),
                new("sequenceNo", "3"),
                new("lastLocationMessageId", "m-1"),
            });
        }

        var options = PgOptions();
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        var adapter = new CandidateDiscoveryAdapter(mux);

        await SeedAsync("W5-P5-A1", MetersNorth(100), PickupLon);
        await SeedAsync("W5-P5-A2", MetersNorth(200), PickupLon);
        var svcA = Service(options, adapter, clock);
        var first = RequireCanonical(await svcA.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Equal(new[] { "W5-P5-A1", "W5-P5-A2" }, first.Attempts.Select(a => a.DriverId).ToArray());

        // Mutate Redis heavily: remove A, add B, move candidates.
        await db.ExecuteAsync("FLUSHALL");
        await SeedAsync("W5-P5-B1", MetersNorth(50), PickupLon);
        await SeedAsync("W5-P5-B2", MetersNorth(120), PickupLon);
        await SeedAsync("W5-P5-B3", MetersNorth(400), PickupLon);

        clock.Advance(TimeSpan.FromHours(2));
        var svcB = Service(options, adapter, clock);
        var replay = RequireCanonical(await svcB.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        AssertCanonicalEqual(first, replay);
        Assert.Equal(Slice2Builders.T0.UtcDateTime, replay.EvaluatedAtUtc);
        var counts = await CountsAsync(tripId, 0);
        Assert.Equal((1, 2), counts);
    }

    [Fact]
    public async Task P7_EmptyCompleteDiscovery_PersistsNonTerminalRoundWithZeroAttempts()
    {
        var tripId = Guid.NewGuid();
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered());
        var svc = Service(PgOptions(), stub);

        var canonical = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        // Complete empty discovery is a PROCESSING round with an empty frozen
        // snapshot and zero READY attempts — NOT NO_DRIVER, NOT terminal.
        Assert.Equal("PROCESSING", canonical.Status);
        Assert.Empty(canonical.Attempts);

        var replay = RequireCanonical(await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        AssertCanonicalEqual(canonical, replay);
        Assert.Equal(1, stub.CallCount);

        var counts = await CountsAsync(tripId, 0);
        Assert.Equal((1, 0), counts);
    }

    [Fact]
    public async Task P8_IncompleteDiscovery_WritesNothingAndAllowsRetry()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var incomplete = new DiscoveryOutcome.Incomplete(
            [Slice2Builders.Raw("W5-P8-D1", 100)], CorruptExcluded: 0,
            QueryDuration: TimeSpan.FromMilliseconds(2), ScannedMembers: 10);
        var svc = Service(options, StubDiscoverySource.Fixed(incomplete));

        var outcome = await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
        Assert.IsType<MatchingRoundOutcome.DiscoveryIncomplete>(outcome);
        Assert.Equal((0, 0), await CountsAsync(tripId, 0));

        // Retry with a complete discovery succeeds: nothing terminal was recorded.
        var retry = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates: Slice2Builders.Raw("W5-P8-D1", 100))));
        var canonical = RequireCanonical(await retry.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Single(canonical.Attempts);
    }

    [Fact]
    public async Task P9_PreEffectRedisDependencyFailure_WritesNothing()
    {
        // PRE_EFFECT scope: discovery fails before any computation or
        // persistence begins, so zero rows is proven for THIS path only.
        // This is not evidence for commit-boundary ambiguity (covered by
        // post-commit/commit-boundary retry tests): a dependency failure
        // around commit observation leaves the durable effect unknown.
        var tripId = Guid.NewGuid();
        var svc = Service(
            PgOptions(),
            StubDiscoverySource.Fixed(new DiscoveryOutcome.DependencyUnavailable("degraded:redis-timeout")));

        var outcome = await svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);

        var unavailable = Assert.IsType<MatchingRoundOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:redis-timeout", unavailable.Reason);
        Assert.Equal((0, 0), await CountsAsync(tripId, 0));
    }

    [Fact]
    public async Task P9_PreEffectPostgresOutage_IsDependencyUnavailableWithoutFabricatedIdentity()
    {
        // PRE_EFFECT scope: the FIRST database touch (pre-discovery replay
        // load) fails with a connection refusal, so discovery never runs
        // (CallCount == 0 proves ordering) and zero rows follow because
        // persistence never starts. This is not evidence for ambiguous
        // commit boundaries: see the post-commit/commit-boundary tests.
        var badOptions = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql("Host=127.0.0.1;Port=1;Database=matching_db;Username=matching_app;Password=matching-test-only;Timeout=5;Command Timeout=5")
            .Options;
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-P9-D1", 100)));
        var svc = Service(badOptions, stub);

        var outcome = await svc.GetOrCreateAsync(Guid.NewGuid(), 0, PickupLat, PickupLon);

        // No success result, no fabricated persisted identity, narrow static
        // token with no SQL text or exception detail.
        var unavailable = Assert.IsType<MatchingRoundOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:matching-db-unavailable", unavailable.Reason);
        Assert.Equal(0, stub.CallCount);
    }

    [Fact]
    public async Task ValidationFailures_WriteNothing()
    {
        var options = PgOptions();
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-V-D1", 100)));
        var svc = Service(options, stub);

        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(
            await svc.GetOrCreateAsync(Guid.Empty, 0, PickupLat, PickupLon));
        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(
            await svc.GetOrCreateAsync(Guid.NewGuid(), -1, PickupLat, PickupLon));
        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(
            await svc.GetOrCreateAsync(Guid.NewGuid(), 0, double.NaN, PickupLon));
        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(
            await svc.GetOrCreateAsync(Guid.NewGuid(), 0, 91, PickupLon));
        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(
            await svc.GetOrCreateAsync(Guid.NewGuid(), 0, PickupLat, 181));

        Assert.Equal(0, stub.CallCount);
    }

    [Fact]
    public async Task Cancellation_BeforeTransaction_WritesNothingAndPropagates()
    {
        var tripId = Guid.NewGuid();
        var svc = Service(
            PgOptions(),
            StubDiscoverySource.Fixed(Slice2Builders.Discovered(
                candidates: Slice2Builders.Raw("W5-C-D1", 100))));

        using var cts = new CancellationTokenSource();
        cts.Cancel();

        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon, cts.Token));
        Assert.Equal((0, 0), await CountsAsync(tripId, 0));
    }

    [Fact]
    public async Task P12_ReservationIdCollision_StaysLoudAndWritesNothing()
    {
        // Seed a canonical round, then force a deterministic duplicate
        // reservationId WITHOUT a round-identity conflict: convergence must
        // NOT trigger, and no unrelated row may be reloaded.
        var tripA = Guid.NewGuid();
        var options = PgOptions();
        var seed = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates: Slice2Builders.Raw("W5-P12-D1", 100))));
        var canonicalA = RequireCanonical(await seed.GetOrCreateAsync(tripA, 0, PickupLat, PickupLon));
        var existingReservation = canonicalA.Attempts[0].ReservationId;

        var tripB = Guid.NewGuid();
        var colliding = Service(
            options,
            StubDiscoverySource.Fixed(Slice2Builders.Discovered(
                candidates: Slice2Builders.Raw("W5-P12-D9", 100))),
            reservationIds: () => existingReservation);

        var ex = await Assert.ThrowsAsync<DbUpdateException>(() =>
            colliding.GetOrCreateAsync(tripB, 0, PickupLat, PickupLon));
        var pg = Assert.IsType<PostgresException>(ex.InnerException);
        Assert.Equal(PostgresErrorCodes.UniqueViolation, pg.SqlState);
        Assert.Equal(MatchingDbContext.ReservationUniqueName, pg.ConstraintName);

        // Failed graph rolled back atomically; the winner is untouched.
        Assert.Equal((0, 0), await CountsAsync(tripB, 0));
        Assert.Equal((1, 1), await CountsAsync(tripA, 0));
    }

    [Fact]
    public async Task P13_MidTransactionFailure_LeavesNoPartialGraph()
    {
        // driver_id is varchar(128): a 200-char id passes service validation
        // but fails at PostgreSQL inside the transaction. The whole
        // round+snapshot+attempts graph must roll back: no partial state.
        var tripId = Guid.NewGuid();
        var overlong = new string('D', 200);
        var svc = Service(PgOptions(), StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(
                candidates:
                [
                    Slice2Builders.Raw(overlong, 100),
                    Slice2Builders.Raw("W5-P13-D2", 200),
                ])));

        await Assert.ThrowsAsync<DbUpdateException>(() =>
            svc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Equal((0, 0), await CountsAsync(tripId, 0));
    }

    [Fact]
    public async Task P14_LoadOrdersByOrdinalRegardlessOfRowOrder()
    {
        // Persist canonically, then re-insert the same attempt rows in reverse
        // add-order. Replay must still return dense 0..N-1 order: proof the
        // load uses explicit ORDER BY ordinal, not database row order.
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var seed = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates:
            [
                Slice2Builders.Raw("W5-P14-D1", 100),
                Slice2Builders.Raw("W5-P14-D2", 200),
                Slice2Builders.Raw("W5-P14-D3", 300),
            ])));
        var canonical = RequireCanonical(await seed.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        await using (var db = new MatchingDbContext(options))
        {
            var rows = await db.MatchingAttempts
                .Where(a => a.TripId == tripId && a.MatchingRound == 0)
                .ToListAsync();
            Assert.Equal(3, rows.Count);
            var copies = rows
                .Select(r => MatchingAttemptRecord.Create(
                    r.TripId, r.MatchingRound, r.Ordinal, r.DriverId, r.ReservationId, r.ObservedDriverVersion, r.CreatedAt))
                .Reverse()
                .ToList();
            db.MatchingAttempts.RemoveRange(rows);
            await db.SaveChangesAsync();
            // Re-add in reverse ordinal order (2, 1, 0).
            foreach (var copy in copies)
                db.MatchingAttempts.Add(copy);
            await db.SaveChangesAsync();
        }

        ICandidateDiscoverySource exploding = new ExplodingDiscoverySource();
        var replay = RequireCanonical(await Service(options, exploding)
            .GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        AssertCanonicalEqual(canonical, replay);
        Assert.Equal(new[] { 0, 1, 2 }, replay.Attempts.Select(a => a.Ordinal).ToArray());
    }

    [Fact]
    public async Task SnapshotLedgerMismatch_FailsLoudly()
    {
        // Contradictory durable state (snapshot says D1, ledger says D-other)
        // must fail loudly, never be silently reordered into validity.
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var seed = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates: Slice2Builders.Raw("W5-P14X-D1", 100))));
        _ = RequireCanonical(await seed.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        await using (var db = new MatchingDbContext(options))
        {
            var attempt = await db.MatchingAttempts
                .SingleAsync(a => a.TripId == tripId && a.MatchingRound == 0);
            db.MatchingAttempts.Remove(attempt);
            await db.SaveChangesAsync();
            db.MatchingAttempts.Add(MatchingAttemptRecord.Create(
                tripId, 0, 0, "W5-P14X-D-OTHER", Guid.NewGuid(), 7, Slice2Builders.T0.UtcDateTime));
            await db.SaveChangesAsync();
        }

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Service(options, new ExplodingDiscoverySource()).GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
    }

    [Fact]
    public async Task NonDenseLedger_FailsLoudly()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var seed = Service(options, StubDiscoverySource.Fixed(
            Slice2Builders.Discovered(candidates:
            [
                Slice2Builders.Raw("W5-P14G-D1", 100),
                Slice2Builders.Raw("W5-P14G-D2", 200),
            ])));
        _ = RequireCanonical(await seed.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));

        await using (var db = new MatchingDbContext(options))
        {
            var rows = await db.MatchingAttempts
                .Where(a => a.TripId == tripId && a.MatchingRound == 0)
                .ToListAsync();
            var copies = rows
                .Select(r => MatchingAttemptRecord.Create(
                    r.TripId, r.MatchingRound, r.Ordinal == 0 ? 0 : 2,
                    r.DriverId, r.ReservationId, r.ObservedDriverVersion, r.CreatedAt))
                .ToList();
            db.MatchingAttempts.RemoveRange(rows);
            await db.SaveChangesAsync();
            foreach (var copy in copies)
                db.MatchingAttempts.Add(copy);
            await db.SaveChangesAsync();
        }

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Service(options, new ExplodingDiscoverySource()).GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
    }

    /// <summary>Discovery must never run on replay: any call is a failure.</summary>
    private sealed class ExplodingDiscoverySource : ICandidateDiscoverySource
    {
        public Task<DiscoveryOutcome> DiscoverAsync(
            double latitude, double longitude, MatchingPolicy policy,
            DateTime evaluatedAtUtc, CancellationToken ct = default) =>
            throw new InvalidOperationException("Discovery must not run for an existing round.");
    }
}
