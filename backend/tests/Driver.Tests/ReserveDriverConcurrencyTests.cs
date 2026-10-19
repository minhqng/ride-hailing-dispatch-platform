using Driver.Application;
using Driver.Infrastructure.Persistence;

namespace Driver.Tests;

// Real-PostgreSQL N-way contention proofs (B-W06-05…B-W06-09, §24 matrix).
// One SHARED service instance per scenario (no process-local semaphore as
// authority — the single-row FOR UPDATE lock is the only contention
// control). Start synchronization uses a Barrier (never sleeps,
// never retry-until-pass); the final authoritative DB state is the oracle.
// Every load-bearing scenario repeats 3 controlled times with fresh
// identities; first-attempt failures are reported, never retried-until-green.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReserveDriverConcurrencyTests
{
    private readonly DriverPostgresFixture _pg;

    public ReserveDriverConcurrencyTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    private static async Task<T> WithWatchdog<T>(Task<T> task, TimeSpan? timeout = null)
    {
        // Bounded watchdog only to detect hangs/starvation (pool exhaustion
        // would surface here instead of being mistaken for correctness).
        return await task.WaitAsync(timeout ?? TimeSpan.FromMinutes(2));
    }

    private static async Task<IReadOnlyList<ReserveDriverOutcome>> RaceAsync(
        ReserveDriverService svc,
        IReadOnlyList<ReserveDriverRequest> requests)
    {
        // Async start gate (never a blocking Barrier, never sleeps, never
        // retry-until-pass): all actors begin ReserveAsync together without
        // parking 100 threadpool threads, so a timeout implicates the
        // database path rather than runner thread starvation.
        var gate = new StartGate(requests.Count);
        using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));
        var tasks = requests.Select(req => Task.Run(async () =>
        {
            await gate.WaitAsync(gateCts.Token);
            return await svc.ReserveAsync(req);
        })).ToArray();
        return await WithWatchdog(Task.WhenAll(tasks));
    }

    private sealed class StartGate
    {
        private int _arrived;
        private readonly TaskCompletionSource _released =
            new(TaskCreationOptions.RunContinuationsAsynchronously);

        public StartGate(int parties)
        {
            Parties = parties;
        }

        public int Parties { get; }

        public Task WaitAsync(CancellationToken ct)
        {
            if (Interlocked.Increment(ref _arrived) == Parties)
                _released.TrySetResult();
            return _released.Task.WaitAsync(TimeSpan.FromSeconds(60), ct);
        }
    }

    [Theory]
    [InlineData(2)]
    [InlineData(10)]
    [InlineData(50)]
    [InlineData(100)]
    public async Task DifferentReservations_SameDriver_ExactlyOneWinner(int n)
    {
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W6-CON-DIFF-{n}-R{run}";
            const int initialVersion = 0;
            await DriverSeed.SeedAvailableAsync(options, driverId, initialVersion);

            var tripIds = Enumerable.Range(0, n).Select(_ => Guid.NewGuid()).ToList();
            var requests = tripIds
                .Select(t => DriverBuilders.Reserve(driverId, t, Guid.NewGuid(), initialVersion))
                .ToList();

            var svc = DriverBuilders.Service(options);
            var outcomes = await RaceAsync(svc, requests);

            var reserved = outcomes.OfType<ReserveDriverOutcome.Reserved>().ToList();
            var conflicts = outcomes.OfType<ReserveDriverOutcome.DefinitivelyRejected>().ToList();
            Assert.Equal(n, outcomes.Count);
            Assert.Single(reserved);
            Assert.Equal(n - 1, conflicts.Count);
            Assert.All(conflicts, conflict => Assert.Equal("different-reservation", conflict.Reason));
            Assert.DoesNotContain(outcomes, o =>
                o is ReserveDriverOutcome.ReplaySuccess or ReserveDriverOutcome.VersionConflict);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(initialVersion + 1, row.Version);
            Assert.Equal(reserved[0].ReservationId, row.ReservationId);
            Assert.Equal(reserved[0].TripId, row.ReservedTripId);
            Assert.Equal(reserved[0].Version, row.Version);
        }
    }

    [Theory]
    [InlineData(10)]
    [InlineData(50)]
    public async Task SameReservation_SameDriver_OneMutation_AllSucceed(int n)
    {
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W6-CON-SAME-{n}-R{run}";
            const int initialVersion = 4;
            await DriverSeed.SeedAvailableAsync(options, driverId, initialVersion);

            var tripId = Guid.NewGuid();
            var reservationId = Guid.NewGuid();
            var requests = Enumerable.Range(0, n)
                .Select(_ => DriverBuilders.Reserve(driverId, tripId, reservationId, initialVersion))
                .ToList();

            var svc = DriverBuilders.Service(options);
            var outcomes = await RaceAsync(svc, requests);

            var reserved = outcomes.OfType<ReserveDriverOutcome.Reserved>().Count();
            var replays = outcomes.OfType<ReserveDriverOutcome.ReplaySuccess>().Count();
            Assert.Equal(n, reserved + replays);
            Assert.Equal(1, reserved);
            Assert.Equal(n - 1, replays);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(initialVersion + 1, row.Version);
            Assert.Equal(reservationId, row.ReservationId);
            Assert.Equal(tripId, row.ReservedTripId);
        }
    }

    [Fact]
    public async Task TwoDrivers_SameTrip_ExactlyOneActiveOwner()
    {
        // Active-trip uniqueness (§13 B): one trip cannot be simultaneously
        // reserved by two drivers. Exactly one winner; the loser is narrowly
        // classified (never a same-driver replay).
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var d1 = $"W6-CON-TRIP-A-{run}";
            var d2 = $"W6-CON-TRIP-B-{run}";
            await DriverSeed.SeedAvailableAsync(options, d1, 0);
            await DriverSeed.SeedAvailableAsync(options, d2, 0);

            var tripId = Guid.NewGuid();
            var svc = DriverBuilders.Service(options);
            var outcomes = await RaceAsync(svc,
            [
                DriverBuilders.Reserve(d1, tripId, Guid.NewGuid(), 0),
                DriverBuilders.Reserve(d2, tripId, Guid.NewGuid(), 0),
            ]);

            var reserved = outcomes.OfType<ReserveDriverOutcome.Reserved>().ToList();
            var conflicts = outcomes.OfType<ReserveDriverOutcome.DifferentReservationConflict>().ToList();
            Assert.Single(reserved);
            Assert.Single(conflicts);
            Assert.Equal("active-trip-owned", conflicts[0].Reason);

            var row1 = await DriverSeed.LoadAsync(options, d1);
            var row2 = await DriverSeed.LoadAsync(options, d2);
            Assert.NotNull(row1);
            Assert.NotNull(row2);
            var winner = row1.Status == DriverRowStatuses.Reserved ? row1 : row2;
            var loser = winner == row1 ? row2 : row1;
            Assert.Equal(tripId, winner.ReservedTripId);
            Assert.Equal(1, winner.Version);
            Assert.Equal(DriverRowStatuses.Available, loser.Status);
            Assert.Equal(0, loser.Version);
            Assert.Null(loser.ReservationId);
        }
    }

    [Fact]
    public async Task TwoDrivers_SameReservation_ExactlyOneOwner()
    {
        // Reservation-identity uniqueness (§14): one R cannot own two
        // drivers. No second reservation, no false replay success, no
        // partially mutated loser row.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var d1 = $"W6-CON-RIDA-{run}";
            var d2 = $"W6-CON-RIDB-{run}";
            await DriverSeed.SeedAvailableAsync(options, d1, 0);
            await DriverSeed.SeedAvailableAsync(options, d2, 0);

            var reservationId = Guid.NewGuid();
            var svc = DriverBuilders.Service(options);
            var outcomes = await RaceAsync(svc,
            [
                DriverBuilders.Reserve(d1, Guid.NewGuid(), reservationId, 0),
                DriverBuilders.Reserve(d2, Guid.NewGuid(), reservationId, 0),
            ]);

            var reserved = outcomes.OfType<ReserveDriverOutcome.Reserved>().ToList();
            var conflicts = outcomes.OfType<ReserveDriverOutcome.DifferentReservationConflict>().ToList();
            Assert.Single(reserved);
            Assert.Single(conflicts);
            Assert.Equal("reservation-identity-unique", conflicts[0].Reason);
            Assert.DoesNotContain(outcomes, o => o is ReserveDriverOutcome.ReplaySuccess);

            var row1 = await DriverSeed.LoadAsync(options, d1);
            var row2 = await DriverSeed.LoadAsync(options, d2);
            Assert.NotNull(row1);
            Assert.NotNull(row2);
            var owners = new[] { row1, row2 }.Where(r => r.ReservationId == reservationId).ToList();
            Assert.Single(owners);
            Assert.Equal(DriverRowStatuses.Reserved, owners[0].Status);
        }
    }
}

