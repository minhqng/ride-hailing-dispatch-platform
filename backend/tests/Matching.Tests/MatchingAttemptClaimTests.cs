using System.Data.Common;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;

namespace Matching.Tests;

// W7 U1 Matching-local durable attempt-state proofs against real PostgreSQL
// (Testcontainers postgres:18.6). No Driver HTTP, no Trip writes, no broker,
// no worker. Final database rows are the oracle; concurrency uses
// TaskCompletionSource barriers and independent DbContexts/services — never
// Thread.Sleep, never retry-until-green. Each race repeats x3 with fresh
// identities.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingAttemptClaimTests
{
    private const double PickupLat = 10.7620;
    private const double PickupLon = 106.6820;

    private readonly MatchingPostgresFixture _pg;

    public MatchingAttemptClaimTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private DbContextOptions<MatchingDbContext> PgOptions() =>
        new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(_pg.ConnectionString)
            .Options;

    private static MatchingRoundService RoundService(
        DbContextOptions<MatchingDbContext> options,
        ICandidateDiscoverySource discovery,
        ManualTimeProvider clock) => new(
            options, discovery, Slice2Builders.Policy(), clock);

    private static MatchingAttemptClaimService ClaimService(
        DbContextOptions<MatchingDbContext> options,
        ManualTimeProvider clock) => new(options, clock);

    private async Task<Guid> CreateRoundAsync(
        DbContextOptions<MatchingDbContext> options,
        Guid tripId,
        int round,
        ManualTimeProvider clock,
        params RawCandidate[] candidates)
    {
        var stub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(candidates: candidates));
        var svc = RoundService(options, stub, clock);
        var outcome = await svc.GetOrCreateAsync(tripId, round, PickupLat, PickupLon);
        var canonical = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(outcome);
        Assert.Equal(candidates.Length, canonical.Attempts.Count);
        return tripId;
    }

    private async Task<List<MatchingAttemptRecord>> LoadAttemptsAsync(
        DbContextOptions<MatchingDbContext> options,
        Guid tripId,
        int round)
    {
        await using var db = new MatchingDbContext(options);
        return await db.MatchingAttempts
            .AsNoTracking()
            .Where(a => a.TripId == tripId && a.MatchingRound == round)
            .OrderBy(a => a.Ordinal)
            .ToListAsync();
    }

    private async Task<string> LoadRoundStatusAsync(
        DbContextOptions<MatchingDbContext> options,
        Guid tripId,
        int round)
    {
        await using var db = new MatchingDbContext(options);
        var row = await db.MatchingRounds
            .AsNoTracking()
            .SingleAsync(r => r.TripId == tripId && r.MatchingRound == round);
        return row.Status;
    }

    /// <summary>
    /// Test-only fixture: directly sets attempt statuses via parameterized
    /// SQL. Explicitly labeled; NEVER a production path. Used to prove
    /// RESERVED/REJECTED gating without an authenticated Driver outcome
    /// source (U1 has none). Production U1 code never writes these states.
    /// </summary>
    private async Task SeedAttemptStatusFixtureAsync(
        DbContextOptions<MatchingDbContext> options,
        Guid tripId,
        int round,
        int ordinal,
        string status)
    {
        await using var db = new MatchingDbContext(options);
        await db.Database.OpenConnectionAsync();
        try
        {
            var conn = db.Database.GetDbConnection();
            await using var cmd = conn.CreateCommand();
            cmd.CommandText =
                "UPDATE matching_attempts SET status = $1, updated_at = now() " +
                "WHERE trip_id = $2 AND matching_round = $3 AND ordinal = $4";
            AddParam(cmd, status);
            AddParam(cmd, tripId);
            AddParam(cmd, round);
            AddParam(cmd, ordinal);
            var affected = await cmd.ExecuteNonQueryAsync();
            Assert.Equal(1, affected);
        }
        finally
        {
            await db.Database.CloseConnectionAsync();
        }
    }

    private static void AddParam(DbCommand cmd, object value)
    {
        var p = cmd.CreateParameter();
        p.Value = value;
        cmd.Parameters.Add(p);
    }

    private sealed class RaceGate
    {
        private int _arrived;
        private readonly TaskCompletionSource _released =
            new(TaskCreationOptions.RunContinuationsAsynchronously);
        public int Parties { get; }
        public RaceGate(int parties) { Parties = parties; }
        public async Task WaitAsync(CancellationToken ct)
        {
            if (Interlocked.Increment(ref _arrived) == Parties)
                _released.TrySetResult();
            await _released.Task.WaitAsync(TimeSpan.FromSeconds(30), ct).ConfigureAwait(false);
        }
    }

    [Fact]
    public async Task FirstReadyClaim_TransitionsDurably_WithSameReservationIdentity()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        await CreateRoundAsync(options, tripId, 0, clock,
            Slice2Builders.Raw("U1-D1", 100),
            Slice2Builders.Raw("U1-D2", 200));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        Assert.All(before, a => Assert.Equal("READY", a.Status));
        var expectedR = before[0].ReservationId;
        var expectedDriver = before[0].DriverId;
        var expectedVersion = before[0].ObservedDriverVersion;

        var claim = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
        var outcome = await claim.TryClaimAsync(tripId, 0, 0);
        var claimed = Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(outcome);
        Assert.Equal(tripId, claimed.Attempt.TripId);
        Assert.Equal(0, claimed.Attempt.Ordinal);
        Assert.Equal(expectedDriver, claimed.Attempt.DriverId);
        Assert.Equal(expectedR, claimed.Attempt.ReservationId);
        Assert.Equal(expectedVersion, claimed.Attempt.ObservedDriverVersion);

        var after = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("IN_FLIGHT", after[0].Status);
        Assert.Equal("READY", after[1].Status);
        // Identity freeze.
        Assert.Equal(expectedR, after[0].ReservationId);
        Assert.Equal(expectedDriver, after[0].DriverId);
        Assert.Equal(expectedVersion, after[0].ObservedDriverVersion);
        Assert.Equal(tripId, after[0].TripId);
        Assert.Equal(0, after[0].Ordinal);
        // Round stays PROCESSING.
        Assert.Equal("PROCESSING", await LoadRoundStatusAsync(options, tripId, 0));
        // updated_at advanced (claim time >= created).
        Assert.True(after[0].UpdatedAt >= after[0].CreatedAt);
    }

    [Fact]
    public async Task DuplicateClaim_N2_ExactlyOneWinner_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            var clock = new ManualTimeProvider(Slice2Builders.T0);
            await CreateRoundAsync(options, tripId, 0, clock,
                Slice2Builders.Raw($"U1-N2-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-N2-D2-r{run}", 200));

            var before = await LoadAttemptsAsync(options, tripId, 0);
            var expectedR = before[0].ReservationId;

            var gate = new RaceGate(2);
            async Task<MatchingAttemptClaimOutcome> WorkerAsync()
            {
                await gate.WaitAsync(CancellationToken.None);
                return await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                    .TryClaimAsync(tripId, 0, 0);
            }

            var results = await Task.WhenAll(WorkerAsync(), WorkerAsync());
            var winners = results.OfType<MatchingAttemptClaimOutcome.Claimed>().ToList();
            var followers = results.OfType<MatchingAttemptClaimOutcome.AlreadyClaimed>().ToList();
            Assert.Equal(1, winners.Count);
            Assert.Equal(1, followers.Count);
            Assert.Equal(expectedR, winners[0].Attempt.ReservationId);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal(1, rows.Count(r => r.Status == "IN_FLIGHT"));
            Assert.Equal("IN_FLIGHT", rows[0].Status);
            Assert.Equal(expectedR, rows[0].ReservationId);
            Assert.Equal("READY", rows[1].Status);
            Assert.Equal(2, rows.Select(r => r.ReservationId).Distinct().Count());
        }
    }

    [Fact]
    public async Task DuplicateClaim_N10_ExactlyOneWinner_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-N10-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-N10-D2-r{run}", 200));

            var before = await LoadAttemptsAsync(options, tripId, 0);
            var expectedR = before[0].ReservationId;

            var gate = new RaceGate(10);
            async Task<MatchingAttemptClaimOutcome> WorkerAsync()
            {
                await gate.WaitAsync(CancellationToken.None);
                return await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                    .TryClaimAsync(tripId, 0, 0);
            }

            var tasks = Enumerable.Range(0, 10).Select(_ => WorkerAsync()).ToArray();
            var results = await Task.WhenAll(tasks);
            Assert.Equal(1, results.OfType<MatchingAttemptClaimOutcome.Claimed>().Count());
            Assert.Equal(9, results.OfType<MatchingAttemptClaimOutcome.AlreadyClaimed>().Count());

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("IN_FLIGHT", rows[0].Status);
            Assert.Equal(expectedR, rows[0].ReservationId);
            Assert.Equal("READY", rows[1].Status);
        }
    }

    [Fact]
    public async Task CompetingOrdinal0vs1_NeverSkips_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-O-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-O-D2-r{run}", 200));

            var gate = new RaceGate(2);
            async Task<MatchingAttemptClaimOutcome> Claim0Async()
            {
                await gate.WaitAsync(CancellationToken.None);
                return await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                    .TryClaimAsync(tripId, 0, 0);
            }
            async Task<MatchingAttemptClaimOutcome> Claim1Async()
            {
                await gate.WaitAsync(CancellationToken.None);
                return await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                    .TryClaimAsync(tripId, 0, 1);
            }

            var task0 = Claim0Async();
            var task1 = Claim1Async();
            var results = await Task.WhenAll(task0, task1);

            // Exactly one IN_FLIGHT total, always ordinal 0; ordinal 1 never wins.
            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal(1, rows.Count(r => r.Status == "IN_FLIGHT"));
            Assert.Equal("IN_FLIGHT", rows[0].Status);
            Assert.Equal("READY", rows[1].Status);

            var claimed = results.OfType<MatchingAttemptClaimOutcome.Claimed>().ToList();
            Assert.Single(claimed);
            Assert.Equal(0, claimed[0].Attempt.Ordinal);

            // The ordinal-1 attempt is blocked (predecessor or active gate),
            // never claimed.
            Assert.DoesNotContain(results, r =>
                r is MatchingAttemptClaimOutcome.Claimed c && c.Attempt.Ordinal == 1);
        }
    }

    [Fact]
    public async Task EarlierReady_BlocksLaterClaim()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-ER-D1", 100),
            Slice2Builders.Raw("U1-ER-D2", 200),
            Slice2Builders.Raw("U1-ER-D3", 300));

        var outcome = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .TryClaimAsync(tripId, 0, 1);
        var blocked = Assert.IsType<MatchingAttemptClaimOutcome.PredecessorNotConclusivelyRejected>(outcome);
        Assert.Equal(0, blocked.BlockingOrdinal);
        Assert.Equal("READY", blocked.BlockingStatus);

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.All(rows, r => Assert.Equal("READY", r.Status));
    }

    [Fact]
    public async Task EarlierInFlight_BlocksLaterClaim_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-EIF-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-EIF-D2-r{run}", 200));

            var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
            Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svc.TryClaimAsync(tripId, 0, 0));

            var blocked = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 1);
            Assert.IsType<MatchingAttemptClaimOutcome.BlockedByActiveAttempt>(blocked);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("IN_FLIGHT", rows[0].Status);
            Assert.Equal("READY", rows[1].Status);
        }
    }

    [Fact]
    public async Task EarlierUnknown_BlocksLaterClaim_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-EU-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-EU-D2-r{run}", 200));

            var before = await LoadAttemptsAsync(options, tripId, 0);
            var r0 = before[0].ReservationId;

            var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
            Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svc.TryClaimAsync(tripId, 0, 0));
            var marked = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .MarkUnknownAsync(tripId, 0, 0, r0);
            Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(marked);

            var blocked = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 1);
            var u = Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(blocked);
            Assert.Equal(0, u.BlockingOrdinal);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("UNKNOWN", rows[0].Status);
            Assert.Equal("READY", rows[1].Status);
            Assert.Equal(r0, rows[0].ReservationId);
        }
    }

    [Fact]
    public async Task EarlierReserved_BlocksLaterClaimPermanently_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-ERS-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-ERS-D2-r{run}", 200));

            // TEST-ONLY fixture: seed conclusive RESERVED (no production
            // writer exists in U1 for this state).
            await SeedAttemptStatusFixtureAsync(options, tripId, 0, 0, "RESERVED");

            var blocked = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 1);
            var w = Assert.IsType<MatchingAttemptClaimOutcome.BlockedByConfirmedWinner>(blocked);
            Assert.Equal(0, w.BlockingOrdinal);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("RESERVED", rows[0].Status);
            Assert.Equal("READY", rows[1].Status);
        }
    }

    [Fact]
    public async Task EarlierRejected_PermitsOnlyImmediateNextOrdinal_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-EJ-D1-r{run}", 100),
                Slice2Builders.Raw($"U1-EJ-D2-r{run}", 200),
                Slice2Builders.Raw($"U1-EJ-D3-r{run}", 300));

            // TEST-ONLY fixture: conclusive REJECTED predecessor.
            await SeedAttemptStatusFixtureAsync(options, tripId, 0, 0, "REJECTED");

            // Ordinal 2 must still be blocked (ordinal 1 READY, not REJECTED).
            var skip = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 2);
            Assert.IsType<MatchingAttemptClaimOutcome.PredecessorNotConclusivelyRejected>(skip);

            // Exactly ordinal 1 may claim.
            var next = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 1);
            var claimed = Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(next);
            Assert.Equal(1, claimed.Attempt.Ordinal);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("REJECTED", rows[0].Status);
            Assert.Equal("IN_FLIGHT", rows[1].Status);
            Assert.Equal("READY", rows[2].Status);
        }
    }

    [Fact]
    public async Task UnknownTransition_IsDurableAndIdempotent()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-UNK-D1", 100),
            Slice2Builders.Raw("U1-UNK-D2", 200));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        var r0 = before[0].ReservationId;

        var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svc.TryClaimAsync(tripId, 0, 0));

        var marked = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(tripId, 0, 0, r0);
        Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(marked);

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("UNKNOWN", rows[0].Status);
        Assert.Equal(r0, rows[0].ReservationId);
        Assert.Equal("U1-UNK-D1", rows[0].DriverId);
        Assert.True(rows[0].UpdatedAt >= rows[0].CreatedAt);

        // Replay is an idempotent no-op: no second write, same state.
        var replay = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(tripId, 0, 0, r0);
        Assert.IsType<MatchingAttemptUnknownOutcome.AlreadyUnknown>(replay);

        var after = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("UNKNOWN", after[0].Status);
        Assert.Equal(r0, after[0].ReservationId);
    }

    [Fact]
    public async Task UnknownOnReady_IsRejectedWithNoMutation()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-UNR-D1", 100));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        var outcome = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(tripId, 0, 0, before[0].ReservationId);
        var invalid = Assert.IsType<MatchingAttemptUnknownOutcome.InvalidTransition>(outcome);
        Assert.Equal("READY", invalid.CurrentStatus);

        var after = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("READY", after[0].Status);
    }

    [Fact]
    public async Task UnknownOnReserved_IsRejectedWithNoMutation()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-UNRS-D1", 100));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        await SeedAttemptStatusFixtureAsync(options, tripId, 0, 0, "RESERVED");

        var outcome = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(tripId, 0, 0, before[0].ReservationId);
        Assert.IsType<MatchingAttemptUnknownOutcome.InvalidTransition>(outcome);

        var after = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("RESERVED", after[0].Status);
    }

    [Fact]
    public async Task UnknownWithWrongReservationId_NeverTransitions()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-WR-D1", 100));

        var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svc.TryClaimAsync(tripId, 0, 0));

        var wrong = Guid.NewGuid();
        var outcome = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(tripId, 0, 0, wrong);
        Assert.IsType<MatchingAttemptUnknownOutcome.ReservationMismatch>(outcome);

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("IN_FLIGHT", rows[0].Status);
    }

    [Fact]
    public async Task Restart_WithInFlight_PreservesStateAndIdentity_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-RSIF-D1-r{run}", 100));

            var before = await LoadAttemptsAsync(options, tripId, 0);
            var svcA = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
            Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svcA.TryClaimAsync(tripId, 0, 0));

            // Fresh process/service instance: new claim service + new context.
            var svcB = ClaimService(
                new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(_pg.ConnectionString).Options,
                new ManualTimeProvider(Slice2Builders.T0.AddHours(1)));
            var inspected = await svcB.InspectAttemptAsync(tripId, 0, 0);
            var found = Assert.IsType<MatchingAttemptInspectOutcome.Found>(inspected);
            Assert.Equal("IN_FLIGHT", found.Attempt.Status);
            Assert.Equal(before[0].ReservationId, found.Attempt.ReservationId);
            Assert.Equal(before[0].DriverId, found.Attempt.DriverId);
            Assert.Equal(before[0].ObservedDriverVersion, found.Attempt.ObservedDriverVersion);
            Assert.Contains("reconciliation-required", found.Attempt.RecoveryReason);

            // No send, no advancement, no remint: ordinal 0 still IN_FLIGHT,
            // no new row, same R.
            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Single(rows);
            Assert.Equal("IN_FLIGHT", rows[0].Status);
            Assert.Equal(before[0].ReservationId, rows[0].ReservationId);
        }
    }

    [Fact]
    public async Task Restart_WithUnknown_PreservesStateAndIdentity_X3()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
                Slice2Builders.Raw($"U1-RSU-D1-r{run}", 100));

            var before = await LoadAttemptsAsync(options, tripId, 0);
            var r0 = before[0].ReservationId;
            var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
            Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await svc.TryClaimAsync(tripId, 0, 0));
            Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(
                await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                    .MarkUnknownAsync(tripId, 0, 0, r0));

            var fresh = ClaimService(
                new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(_pg.ConnectionString).Options,
                new ManualTimeProvider(Slice2Builders.T0.AddHours(2)));
            var inspected = await fresh.InspectAttemptAsync(tripId, 0, 0);
            var found = Assert.IsType<MatchingAttemptInspectOutcome.Found>(inspected);
            Assert.Equal("UNKNOWN", found.Attempt.Status);
            Assert.Equal(r0, found.Attempt.ReservationId);
            Assert.Contains("reconciliation-required", found.Attempt.RecoveryReason);

            var rows = await LoadAttemptsAsync(options, tripId, 0);
            Assert.Equal("UNKNOWN", rows[0].Status);
            Assert.Equal(r0, rows[0].ReservationId);
        }
    }

    [Fact]
    public async Task W5GetOrCreate_AfterClaim_DoesNotRegenerateIdentitiesOrSnapshot()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        await CreateRoundAsync(options, tripId, 0, clock,
            Slice2Builders.Raw("U1-REPLAY-D1", 100),
            Slice2Builders.Raw("U1-REPLAY-D2", 200));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        var r0 = before[0].ReservationId;
        var r1 = before[1].ReservationId;

        // Claim ordinal 0, then mark UNKNOWN: ledger no longer all-READY.
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(
            await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0)).TryClaimAsync(tripId, 0, 0));
        Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(
            await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0)).MarkUnknownAsync(tripId, 0, 0, r0));

        // W5 replay must load the durable canonical ledger, not regenerate.
        var exploding = new ExplodingDiscovery();
        var replaySvc = RoundService(options, exploding, new ManualTimeProvider(Slice2Builders.T0.AddHours(5)));
        var replay = await replaySvc.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
        var canonical = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(replay);
        Assert.Equal(new[] { r0, r1 }, canonical.Attempts.Select(a => a.ReservationId).ToArray());
        Assert.Equal(new[] { "U1-REPLAY-D1", "U1-REPLAY-D2" }, canonical.Attempts.Select(a => a.DriverId).ToArray());
        Assert.Equal(0, exploding.CallCount);

        // Durable statuses preserved (not reset to READY).
        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("UNKNOWN", rows[0].Status);
        Assert.Equal("READY", rows[1].Status);
        Assert.Equal(r0, rows[0].ReservationId);
        Assert.Equal(r1, rows[1].ReservationId);
    }

    [Fact]
    public async Task W5GetOrCreate_AfterInFlight_PreservesLedger()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-REPLAY-IF-D1", 100));

        var before = await LoadAttemptsAsync(options, tripId, 0);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(
            await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0)).TryClaimAsync(tripId, 0, 0));

        var replay = await RoundService(options, new ExplodingDiscovery(), new ManualTimeProvider(Slice2Builders.T0))
            .GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
        var canonical = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(replay);
        Assert.Equal(before[0].ReservationId, canonical.Attempts[0].ReservationId);

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("IN_FLIGHT", rows[0].Status);
    }

    [Fact]
    public async Task UnexpectedUniqueness_StaysLoud_NotFabricatedConflict()
    {
        // 23505 on reservation UNIQUE or attempt PK is never claim
        // contention: classifier must be false, and the error loud.
        Assert.False(MatchingAttemptClaimService.IsRoundClaimConflict(
            new DbUpdateException("x", new PostgresException("x", "FATAL", "FATAL", PostgresErrorCodes.UniqueViolation,
                null, null, 0, 0, null, null, null, null, null, null,
                MatchingDbContext.ReservationUniqueName, null, null, null))));
        Assert.False(MatchingAttemptClaimService.IsRoundClaimConflict(
            new DbUpdateException("x", new PostgresException("x", "FATAL", "FATAL", PostgresErrorCodes.UniqueViolation,
                null, null, 0, 0, null, null, null, null, null, null,
                MatchingDbContext.AttemptPkName, null, null, null))));
        Assert.True(MatchingAttemptClaimService.IsRoundClaimConflict(
            new DbUpdateException("x", new PostgresException("x", "FATAL", "FATAL", PostgresErrorCodes.UniqueViolation,
                null, null, 0, 0, null, null, null, null, null, null,
                MatchingDbContext.RoundClaimIndexName, null, null, null))));

        // Direct reservation-identity collision via raw insert stays loud
        // (DbUpdateException/PostgresException), never mapped to a follower.
        var tripA = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripA, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-LOUD-D1", 100));
        var rowsA = await LoadAttemptsAsync(options, tripA, 0);
        var dupR = rowsA[0].ReservationId;

        await using var db = new MatchingDbContext(options);
        db.MatchingAttempts.Add(MatchingAttemptRecord.Create(
            Guid.NewGuid(), 9, 0, "U1-LOUD-D9", dupR, 7, Slice2Builders.T0.UtcDateTime));
        var ex = await Assert.ThrowsAsync<DbUpdateException>(() => db.SaveChangesAsync());
        Assert.False(MatchingAttemptClaimService.IsRoundClaimConflict(ex));
        Assert.False(MatchingAttemptClaimService.IsConnectionFailure(ex));
    }

    [Fact]
    public async Task MatchingPostgresOutage_ReturnsDependencyUnavailable()
    {
        var badOptions = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql("Host=127.0.0.1;Port=1;Database=matching_db;Username=matching_app;Password=matching-test-only;Timeout=5;Command Timeout=5")
            .Options;
        var svc = ClaimService(badOptions, new ManualTimeProvider(Slice2Builders.T0));

        var claim = await svc.TryClaimAsync(Guid.NewGuid(), 0, 0);
        var unavailable = Assert.IsType<MatchingAttemptClaimOutcome.DependencyUnavailable>(claim);
        Assert.Equal("degraded:matching-db-unavailable", unavailable.Reason);

        var unknown = await svc.MarkUnknownAsync(Guid.NewGuid(), 0, 0, Guid.NewGuid());
        Assert.IsType<MatchingAttemptUnknownOutcome.DependencyUnavailable>(unknown);

        var inspect = await svc.InspectAttemptAsync(Guid.NewGuid(), 0, 0);
        Assert.IsType<MatchingAttemptInspectOutcome.DependencyUnavailable>(inspect);
    }

    [Fact]
    public async Task CancellationDuringClaim_PropagatesWithoutFalseResult()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-CANCEL-D1", 100));

        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
                .TryClaimAsync(tripId, 0, 0, cts.Token));

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("READY", rows[0].Status);
    }

    [Fact]
    public async Task ClaimSql_UsesRoundLockAndFencedPredicate()
    {
        // Inspects the exact production SQL strings executed by the claim
        // path (parameterized NpgsqlCommand, not EF-composed LINQ). Behavior
        // proofs above execute these strings against real PostgreSQL; here
        // the shape itself is asserted: round-row FOR UPDATE lock, ordered
        // ledger load, fenced READY predicate, fenced IN_FLIGHT+reservation
        // predicate. No dynamic SQL composition (all values are parameters).
        Assert.Contains("FOR UPDATE", MatchingAttemptClaimService.RoundLockSql, StringComparison.Ordinal);
        Assert.Contains("WHERE trip_id = $1 AND matching_round = $2 FOR UPDATE",
            MatchingAttemptClaimService.RoundLockSql, StringComparison.Ordinal);

        Assert.Contains("ORDER BY ordinal",
            MatchingAttemptClaimService.LoadAttemptsSql, StringComparison.Ordinal);

        Assert.Contains("SET status = $1",
            MatchingAttemptClaimService.ClaimUpdateSql, StringComparison.Ordinal);
        Assert.Contains("AND status = 'READY'",
            MatchingAttemptClaimService.ClaimUpdateSql, StringComparison.Ordinal);

        Assert.Contains("SET status = 'UNKNOWN'",
            MatchingAttemptClaimService.UnknownUpdateSql, StringComparison.Ordinal);
        Assert.Contains("AND reservation_id = $5 AND status = 'IN_FLIGHT'",
            MatchingAttemptClaimService.UnknownUpdateSql, StringComparison.Ordinal);

        // And the behavior proof: a real claim still commits exactly one row.
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-SQL-D1", 100));
        var outcome = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .TryClaimAsync(tripId, 0, 0);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(outcome);
    }

    [Fact]
    public async Task PartialUniqueIndex_PreventsSecondWinner_WhenLockSkipped()
    {
        // Even if a future writer skips the round lock, the database defense
        // must reject a second IN_FLIGHT/UNKNOWN/RESERVED owner in the round.
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-DBDEF-D1", 100),
            Slice2Builders.Raw("U1-DBDEF-D2", 200));

        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(
            await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0)).TryClaimAsync(tripId, 0, 0));

        // Bypass the service: direct fenced-less UPDATE of ordinal 1 to
        // IN_FLIGHT must violate UX_matching_attempts_round_claim.
        await using var db = new MatchingDbContext(options);
        await db.Database.OpenConnectionAsync();
        try
        {
            var conn = db.Database.GetDbConnection();
            await using var cmd = conn.CreateCommand();
            cmd.CommandText =
                "UPDATE matching_attempts SET status = 'IN_FLIGHT' " +
                "WHERE trip_id = $1 AND matching_round = $2 AND ordinal = $3";
            AddParam(cmd, tripId);
            AddParam(cmd, 0);
            AddParam(cmd, 1);
            var ex = await Assert.ThrowsAsync<PostgresException>(() => cmd.ExecuteNonQueryAsync());
            Assert.Equal(PostgresErrorCodes.UniqueViolation, ex.SqlState);
            Assert.Equal(MatchingDbContext.RoundClaimIndexName, ex.ConstraintName);
        }
        finally
        {
            await db.Database.CloseConnectionAsync();
        }

        var rows = await LoadAttemptsAsync(options, tripId, 0);
        Assert.Equal("IN_FLIGHT", rows[0].Status);
        Assert.Equal("READY", rows[1].Status);
    }

    [Fact]
    public async Task PartialUniqueIndex_KeepsProtectingAfterReserved()
    {
        // The winner fence must survive IN_FLIGHT→RESERVED: a RESERVED row
        // keeps blocking a later IN_FLIGHT claim at the database level.
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-DBWIN-D1", 100),
            Slice2Builders.Raw("U1-DBWIN-D2", 200));

        await SeedAttemptStatusFixtureAsync(options, tripId, 0, 0, "RESERVED");

        await using var db = new MatchingDbContext(options);
        await db.Database.OpenConnectionAsync();
        try
        {
            var conn = db.Database.GetDbConnection();
            await using var cmd = conn.CreateCommand();
            cmd.CommandText =
                "UPDATE matching_attempts SET status = 'IN_FLIGHT' " +
                "WHERE trip_id = $1 AND matching_round = $2 AND ordinal = $3";
            AddParam(cmd, tripId);
            AddParam(cmd, 0);
            AddParam(cmd, 1);
            var ex = await Assert.ThrowsAsync<PostgresException>(() => cmd.ExecuteNonQueryAsync());
            Assert.Equal(MatchingDbContext.RoundClaimIndexName, ex.ConstraintName);
        }
        finally
        {
            await db.Database.CloseConnectionAsync();
        }
    }

    [Fact]
    public async Task Claim_ValidatesInputs()
    {
        var options = PgOptions();
        var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
        Assert.IsType<MatchingAttemptClaimOutcome.ValidationFailure>(
            await svc.TryClaimAsync(Guid.Empty, 0, 0));
        Assert.IsType<MatchingAttemptClaimOutcome.ValidationFailure>(
            await svc.TryClaimAsync(Guid.NewGuid(), -1, 0));
        Assert.IsType<MatchingAttemptClaimOutcome.ValidationFailure>(
            await svc.TryClaimAsync(Guid.NewGuid(), 0, -1));

        var unknown = await ClaimService(options, new ManualTimeProvider(Slice2Builders.T0))
            .MarkUnknownAsync(Guid.Empty, 0, 0, Guid.NewGuid());
        Assert.IsType<MatchingAttemptUnknownOutcome.ValidationFailure>(unknown);
    }

    [Fact]
    public async Task Claim_MissingRoundOrAttempt_ReturnsNotFound()
    {
        var options = PgOptions();
        var svc = ClaimService(options, new ManualTimeProvider(Slice2Builders.T0));
        var missingRound = await svc.TryClaimAsync(Guid.NewGuid(), 0, 0);
        Assert.IsType<MatchingAttemptClaimOutcome.RoundNotFound>(missingRound);

        var tripId = Guid.NewGuid();
        await CreateRoundAsync(options, tripId, 0, new ManualTimeProvider(Slice2Builders.T0),
            Slice2Builders.Raw("U1-NF-D1", 100));
        var missingOrdinal = await svc.TryClaimAsync(tripId, 0, 9);
        Assert.IsType<MatchingAttemptClaimOutcome.AttemptNotFound>(missingOrdinal);
    }

    private sealed class ExplodingDiscovery : ICandidateDiscoverySource
    {
        public int CallCount;
        public Task<DiscoveryOutcome> DiscoverAsync(
            double latitude, double longitude, MatchingPolicy policy,
            DateTime evaluatedAtUtc, CancellationToken ct = default)
        {
            Interlocked.Increment(ref CallCount);
            throw new InvalidOperationException("Discovery must not run for an existing round.");
        }
    }

    private sealed class CapturingInterceptor : DbCommandInterceptor
    {
        public readonly List<string> Commands = new();
        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result,
            CancellationToken cancellationToken = default)
        {
            lock (Commands) Commands.Add(command.CommandText);
            return base.ReaderExecutingAsync(command, eventData, result, cancellationToken);
        }
        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<int> result,
            CancellationToken cancellationToken = default)
        {
            lock (Commands) Commands.Add(command.CommandText);
            return base.NonQueryExecutingAsync(command, eventData, result, cancellationToken);
        }
    }
}
