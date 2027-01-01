using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Tests;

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
            MatchingTestBuilders.Policy(),
            new ManualTimeProvider(MatchingTestBuilders.T0));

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
    public async Task ConcurrentIdenticalProposal_ConvergesToOneCanonicalSequence()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            var gate = new RaceGate(2);
            var proposal = MatchingTestBuilders.Discovered(candidates:
            [
                MatchingTestBuilders.Raw("IDENTICAL-D1", 100),
                MatchingTestBuilders.Raw("IDENTICAL-D2", 200),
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
            Assert.Equal(new[] { "IDENTICAL-D1", "IDENTICAL-D2" }, db.Rows.Select(r => r.DriverId).ToArray());
            Assert.Equal(2, db.Rows.Select(r => r.ReservationId).Distinct().Count());
            Assert.Equal(
                a.Attempts.Select(x => x.ReservationId).ToArray(),
                db.Rows.Select(r => r.ReservationId).ToArray());
        }
    }

    [Fact]
    public async Task ConcurrentDivergentProposal_FirstWriteWinsExactly()
    {
        for (var run = 0; run < 3; run++)
        {
            var tripId = Guid.NewGuid();
            var options = PgOptions();
            var gate = new RaceGate(2);
            var proposalA = MatchingTestBuilders.Discovered(candidates:
            [
                MatchingTestBuilders.Raw("DIVERGENT-D1", 100),
                MatchingTestBuilders.Raw("DIVERGENT-D2", 200),
            ]);
            var proposalB = MatchingTestBuilders.Discovered(candidates:
            [
                MatchingTestBuilders.Raw("DIVERGENT-D3", 100),
                MatchingTestBuilders.Raw("DIVERGENT-D4", 200),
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

            var drivers = db.Rows.Select(r => r.DriverId).ToArray();
            var isA = drivers.SequenceEqual(["DIVERGENT-D1", "DIVERGENT-D2"]);
            var isB = drivers.SequenceEqual(["DIVERGENT-D3", "DIVERGENT-D4"]);
            Assert.True(isA || isB);
            Assert.False(drivers.Contains("DIVERGENT-D1") && drivers.Contains("DIVERGENT-D3"));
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
        var proposal = MatchingTestBuilders.Discovered(candidates:
        [
            MatchingTestBuilders.Raw("THREE-CALLERS-D1", 100),
            MatchingTestBuilders.Raw("THREE-CALLERS-D2", 200),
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
