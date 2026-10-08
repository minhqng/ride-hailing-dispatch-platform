using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Tests;

// Slice-2 concurrency proofs P10/P11 (+ N=3) against real PostgreSQL.
// Duplicate same-round creates are orchestrated with a TaskCompletionSource
// gate inside stub discovery (two independent services/contexts, never one
// shared DbContext), so both actors provably pass the no-row load before
// either inserts — no Task.Delay/Sleep/retry-until-pass. Final database
// state is the oracle; each scenario repeats x3 with fresh identities.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingRoundConcurrencyTests
{
    private const double PickupLat = 10.7620;
    private const double PickupLon = 106.6820;

    private readonly MatchingPostgresFixture _pg;

    public MatchingRoundConcurrencyTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private DbContextOptions<MatchingDbContext> PgOptions() =>
        new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(_pg.ConnectionString)
            .Options;

    private static MatchingRoundService Service(
        DbContextOptions<MatchingDbContext> options,
        ICandidateDiscoverySource discovery) => new(
            options,
            discovery,
            Slice2Builders.Policy(),
            new ManualTimeProvider(Slice2Builders.T0));

    private sealed class RaceGate
    {
        private int _arrived;
        private readonly TaskCompletionSource _released =
            new(TaskCreationOptions.RunContinuationsAsynchronously);

        public int Parties { get; }

        public RaceGate(int parties)
        {
            Parties = parties;
        }

        public async Task WaitAsync(CancellationToken ct)
        {
            if (Interlocked.Increment(ref _arrived) == Parties)
                _released.TrySetResult();
            await _released.Task.WaitAsync(TimeSpan.FromSeconds(30), ct).ConfigureAwait(false);
        }
    }

    private static StubDiscoverySource GatedRaceSource(
        RaceGate gate,
        Func<int, DiscoveryOutcome> outcomeForCall) =>
        new(outcomeForCall, ct => gate.WaitAsync(ct));

    private async Task<(int Rounds, int Attempts, List<MatchingAttemptRecord> Rows)> LoadDbAsync(
        DbContextOptions<MatchingDbContext> options,
        Guid tripId,
        int round)
    {
        await using var db = new MatchingDbContext(options);
        var rounds = await db.MatchingRounds.CountAsync(r => r.TripId == tripId && r.MatchingRound == round);
        var rows = await db.MatchingAttempts
            .AsNoTracking()
            .Where(a => a.TripId == tripId && a.MatchingRound == round)
            .OrderBy(a => a.Ordinal)
            .ToListAsync();
        return (rounds, rows.Count, rows);
    }

    private static void AssertCallerEquality(
        MatchingRoundOutcome.CanonicalRound a,
        MatchingRoundOutcome.CanonicalRound b)
    {
        Assert.Equal(a.TripId, b.TripId);
        Assert.Equal(a.MatchingRound, b.MatchingRound);
        Assert.Equal(a.EvaluatedAtUtc, b.EvaluatedAtUtc);
        Assert.Equal(
            a.Attempts.Select(x => x.ReservationId).ToArray(),
            b.Attempts.Select(x => x.ReservationId).ToArray());
        Assert.Equal(
            a.Attempts.Select(x => x.DriverId).ToArray(),
            b.Attempts.Select(x => x.DriverId).ToArray());
        Assert.Equal(
            a.Attempts.Select(x => x.Ordinal).ToArray(),
            b.Attempts.Select(x => x.Ordinal).ToArray());
    }

    [Fact]
    public async Task P10_ConcurrentIdenticalProposal_ConvergesToOneCanonicalSequence()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            var gate = new RaceGate(2);
            var proposal = Slice2Builders.Discovered(candidates:
            [
                Slice2Builders.Raw("W5-P10-D1", 100),
                Slice2Builders.Raw("W5-P10-D2", 200),
            ]);
            var stub = GatedRaceSource(gate, _ => proposal);
            var svcA = Service(options, stub);
            var svcB = Service(options, stub);

            var taskA = svcA.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
            var taskB = svcB.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
            var results = await Task.WhenAll(taskA, taskB);

            var a = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(results[0]);
            var b = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(results[1]);
            AssertCallerEquality(a, b);

            var db = await LoadDbAsync(options, tripId, 0);
            Assert.Equal(1, db.Rounds);
            Assert.Equal(2, db.Attempts);
            Assert.Equal(new[] { 0, 1 }, db.Rows.Select(r => r.Ordinal).ToArray());
            Assert.Equal(new[] { "W5-P10-D1", "W5-P10-D2" }, db.Rows.Select(r => r.DriverId).ToArray());
            Assert.Equal(2, db.Rows.Select(r => r.ReservationId).Distinct().Count());
            Assert.Equal(
                a.Attempts.Select(x => x.ReservationId).ToArray(),
                db.Rows.Select(r => r.ReservationId).ToArray());
        }
    }

    [Fact]
    public async Task P11_ConcurrentDivergentProposal_FirstWriteWinsExactly()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            var gate = new RaceGate(2);
            var proposalA = Slice2Builders.Discovered(candidates:
            [
                Slice2Builders.Raw("W5-P11-D1", 100),
                Slice2Builders.Raw("W5-P11-D2", 200),
            ]);
            var proposalB = Slice2Builders.Discovered(candidates:
            [
                Slice2Builders.Raw("W5-P11-D3", 100),
                Slice2Builders.Raw("W5-P11-D4", 200),
            ]);
            var stub = GatedRaceSource(gate, call => call == 1 ? proposalA : proposalB);
            var svcA = Service(options, stub);
            var svcB = Service(options, stub);

            var taskA = svcA.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
            var taskB = svcB.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
            var results = await Task.WhenAll(taskA, taskB);

            var a = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(results[0]);
            var b = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(results[1]);

            // Both callers converge to the same canonical winner.
            AssertCallerEquality(a, b);

            var db = await LoadDbAsync(options, tripId, 0);
            Assert.Equal(1, db.Rounds);
            Assert.Equal(2, db.Attempts);

            // Final state equals exactly proposal A or exactly proposal B:
            // never a union, never an interleave, never a mixed
            // snapshot-A/attempts-B graph (load-time coherence would fail).
            var drivers = db.Rows.Select(r => r.DriverId).ToArray();
            var isA = drivers.SequenceEqual(["W5-P11-D1", "W5-P11-D2"]);
            var isB = drivers.SequenceEqual(["W5-P11-D3", "W5-P11-D4"]);
            Assert.True(isA || isB);
            Assert.False(drivers.Contains("W5-P11-D1") && drivers.Contains("W5-P11-D3"));
            Assert.Equal(
                a.Attempts.Select(x => x.DriverId).ToArray(),
                drivers);
            Assert.Equal(
                a.Attempts.Select(x => x.ReservationId).ToArray(),
                db.Rows.Select(r => r.ReservationId).ToArray());
        }
    }

    [Fact]
    public async Task ConcurrentThreeCallers_ConvergeToOneSequence()
    {
        var tripId = Guid.NewGuid();
        var options = PgOptions();
        var gate = new RaceGate(3);
        var proposal = Slice2Builders.Discovered(candidates:
        [
            Slice2Builders.Raw("W5-PN3-D1", 100),
            Slice2Builders.Raw("W5-PN3-D2", 200),
        ]);
        var stub = GatedRaceSource(gate, _ => proposal);

        var tasks = new[]
        {
            Service(options, stub).GetOrCreateAsync(tripId, 0, PickupLat, PickupLon),
            Service(options, stub).GetOrCreateAsync(tripId, 0, PickupLat, PickupLon),
            Service(options, stub).GetOrCreateAsync(tripId, 0, PickupLat, PickupLon),
        };
        var results = await Task.WhenAll(tasks);

        var canonicals = results
            .Select(r => Assert.IsType<MatchingRoundOutcome.CanonicalRound>(r))
            .ToList();
        AssertCallerEquality(canonicals[0], canonicals[1]);
        AssertCallerEquality(canonicals[0], canonicals[2]);

        var db = await LoadDbAsync(options, tripId, 0);
        Assert.Equal(1, db.Rounds);
        Assert.Equal(2, db.Attempts);
    }
}
