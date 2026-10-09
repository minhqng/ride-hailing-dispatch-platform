using Driver.Application;
using Driver.Infrastructure.Persistence;
using Npgsql;

namespace Driver.Tests;

// Real-PostgreSQL release-concurrency proofs (§§20, 22, 23): ABA
// stale-release fencing, Release-vs-Reserve both orderings, dual-release
// exactly-once, and cross-driver same-trip with history. Every scenario
// repeats 3 controlled times with fresh identities; the final DB
// (driver row + history row) is the oracle. No sleeps, no blind retries.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReleaseConcurrencyTests
{
    private readonly DriverPostgresFixture _pg;

    public ReleaseConcurrencyTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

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

    private static async Task WaitForLockWaiterAsync(string connectionString, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow + timeout;
        while (DateTime.UtcNow < deadline)
        {
            await using var probe = new NpgsqlConnection(connectionString);
            await probe.OpenAsync();
            await using var cmd = new NpgsqlCommand(
                "SELECT count(*) FROM pg_locks WHERE NOT granted", probe);
            if ((long)(await cmd.ExecuteScalarAsync())! >= 1)
                return;
            await Task.Delay(25);
        }

        throw new TimeoutException("Lock waiter never appeared.");
    }

    [Fact]
    public async Task AbaStaleRelease_NeverFreesNewerReservation()
    {
        // D RESERVED(R1,T1) at v → release R1 → reserve R2/T2 → late
        // Release(R1,T1). Final: RESERVED(R2,T2) at R2's version, R2 history
        // active, R1 history released. No resurrection, no compensation via
        // driverId alone.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-ABA-D-{run}";
            var r1 = Guid.NewGuid();
            var t1 = Guid.NewGuid();
            var r2 = Guid.NewGuid();
            var t2 = Guid.NewGuid();
            await DriverSeed.SeedReservedAsync(options, driverId, 0, r1, t1);

            var release = DriverBuilders.ReleaseService(options);
            var reserve = DriverBuilders.Service(options);

            Assert.IsType<ReleaseDriverOutcome.Released>(
                await release.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1)));
            Assert.IsType<ReserveDriverOutcome.Reserved>(
                await reserve.ReserveAsync(DriverBuilders.Reserve(driverId, t2, r2, 1)));

            var late = await release.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1));
            var stale = Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(late);
            Assert.Equal("stale-reservation", stale.Reason);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(r2, row.ReservationId);
            Assert.Equal(t2, row.ReservedTripId);
            Assert.Equal(2, row.Version);

            var h1 = await DriverSeed.LoadHistoryAsync(options, r1);
            Assert.NotNull(h1);
            Assert.NotNull(h1.ReleasedAt);
            var h2 = await DriverSeed.LoadHistoryAsync(options, r2);
            Assert.NotNull(h2);
            Assert.Null(h2.ReleasedAt);
            Assert.Equal(driverId, h2.DriverId);
        }
    }

    [Fact]
    public async Task ReleaseVsReserve_BothOrders_LegalFinalState()
    {
        // From D RESERVED(R1) at v: A=Release(R1), B=Reserve(R2, expected v).
        // Reserve-first → B conflicts on R1, A releases. Release-first → B
        // sees AVAILABLE v+1 and version-conflicts. No double owner, no lost
        // increment, no stale release of R2.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-RVR-D-{run}";
            var r1 = Guid.NewGuid();
            var t1 = Guid.NewGuid();
            var r2 = Guid.NewGuid();
            var t2 = Guid.NewGuid();
            await DriverSeed.SeedReservedAsync(options, driverId, 0, r1, t1);

            // Separate service instances = independent DbContexts/connections.
            var releaseSvc = DriverBuilders.ReleaseService(options);
            var reserveSvc = DriverBuilders.Service(options);
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));

            var releaseTask = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await releaseSvc.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1));
            });
            var reserveTask = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await reserveSvc.ReserveAsync(DriverBuilders.Reserve(driverId, t2, r2, 0));
            });

            var releaseOutcome = await releaseTask.WaitAsync(TimeSpan.FromMinutes(2));
            var reserveOutcome = await reserveTask.WaitAsync(TimeSpan.FromMinutes(2));

            Assert.IsType<ReleaseDriverOutcome.Released>(releaseOutcome);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);

            if (reserveOutcome is ReserveDriverOutcome.DifferentReservationConflict)
            {
                // Reserve locked first: saw R1, conflicted; release then won.
                Assert.Equal(DriverRowStatuses.Available, row.Status);
                Assert.Equal(1, row.Version);
                Assert.Null(await DriverSeed.LoadHistoryAsync(options, r2));
            }
            else
            {
                // Release committed first: reserve saw AVAILABLE v+1.
                var versionConflict = Assert.IsType<ReserveDriverOutcome.VersionConflict>(reserveOutcome);
                Assert.Equal(1, versionConflict.CurrentVersion);
                Assert.Equal(DriverRowStatuses.Available, row.Status);
                Assert.Equal(1, row.Version);
                Assert.Null(await DriverSeed.LoadHistoryAsync(options, r2));
            }

            var h1 = await DriverSeed.LoadHistoryAsync(options, r1);
            Assert.NotNull(h1);
            Assert.NotNull(h1.ReleasedAt);
        }
    }

    [Fact]
    public async Task DualRelease_SingleTransition_BothObserveCompatibleOutcome()
    {
        // Two concurrent Release(D,T1,R1) against current R1: one state
        // transition, one increment, one history completion; the pair is
        // exactly {Released, ReplayAlreadyReleased} — never two mutations,
        // never a 23505 converted into false success.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-DREL-D-{run}";
            var r1 = Guid.NewGuid();
            var t1 = Guid.NewGuid();
            await DriverSeed.SeedReservedAsync(options, driverId, 0, r1, t1);

            var svcA = DriverBuilders.ReleaseService(options);
            var svcB = DriverBuilders.ReleaseService(options);
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await svcA.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1));
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await svcB.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1));
            });

            var outcomes = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));
            Assert.Single(outcomes.OfType<ReleaseDriverOutcome.Released>());
            Assert.Single(outcomes.OfType<ReleaseDriverOutcome.ReplayAlreadyReleased>());

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Available, row.Status);
            Assert.Equal(1, row.Version);

            var history = await DriverSeed.LoadHistoryAsync(options, r1);
            Assert.NotNull(history);
            Assert.NotNull(history.ReleasedAt);
        }
    }

    [Fact]
    public async Task TwoDrivers_SameTrip_ExactlyOneOwner_WithHistory()
    {
        // W6 active-trip uniqueness preserved with the history write in the
        // path: exactly one winner, one history row for the trip, the loser
        // row clean and history-free (loser tx rolled back whole).
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var d1 = $"W7-TRIP-A-{run}";
            var d2 = $"W7-TRIP-B-{run}";
            await DriverSeed.SeedAvailableAsync(options, d1, 0);
            await DriverSeed.SeedAvailableAsync(options, d2, 0);

            var tripId = Guid.NewGuid();
            var r1 = Guid.NewGuid();
            var r2 = Guid.NewGuid();

            var svcA = DriverBuilders.Service(options);
            var svcB = DriverBuilders.Service(options);
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return (Outcome: await svcA.ReserveAsync(DriverBuilders.Reserve(d1, tripId, r1, 0)), Reservation: r1, Driver: d1);
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return (Outcome: await svcB.ReserveAsync(DriverBuilders.Reserve(d2, tripId, r2, 0)), Reservation: r2, Driver: d2);
            });

            var results = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));
            Assert.Single(results, x => x.Outcome is ReserveDriverOutcome.Reserved);
            var conflict = Assert.Single(results, x => x.Outcome is ReserveDriverOutcome.DifferentReservationConflict);
            Assert.Equal("active-trip-owned",
                ((ReserveDriverOutcome.DifferentReservationConflict)conflict.Outcome).Reason);

            var winner = results.Single(x => x.Outcome is ReserveDriverOutcome.Reserved);
            var loser = results.Single(x => x.Outcome is ReserveDriverOutcome.DifferentReservationConflict);

            var winnerRow = await DriverSeed.LoadAsync(options, winner.Driver);
            Assert.NotNull(winnerRow);
            Assert.Equal(DriverRowStatuses.Reserved, winnerRow.Status);
            Assert.Equal(tripId, winnerRow.ReservedTripId);

            var loserRow = await DriverSeed.LoadAsync(options, loser.Driver);
            Assert.NotNull(loserRow);
            Assert.Equal(DriverRowStatuses.Available, loserRow.Status);
            Assert.Equal(0, loserRow.Version);

            Assert.NotNull(await DriverSeed.LoadHistoryAsync(options, winner.Reservation));
            Assert.Null(await DriverSeed.LoadHistoryAsync(options, loser.Reservation));
        }
    }

    [Fact]
    public async Task TwoDrivers_SameReservation_HistoryArbiter_ExactlyOneOwner()
    {
        // P12 race form: concurrent same-R on distinct drivers. The history
        // PK arbitrates; the loser rolls back whole (driver row untouched,
        // no history for its attempt) with the stable unique token.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var d1 = $"W7-RID-A-{run}";
            var d2 = $"W7-RID-B-{run}";
            await DriverSeed.SeedAvailableAsync(options, d1, 0);
            await DriverSeed.SeedAvailableAsync(options, d2, 0);

            var r = Guid.NewGuid();
            var svcA = DriverBuilders.Service(options);
            var svcB = DriverBuilders.Service(options);
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return (Driver: d1, Outcome: await svcA.ReserveAsync(
                    DriverBuilders.Reserve(d1, Guid.NewGuid(), r, 0)));
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return (Driver: d2, Outcome: await svcB.ReserveAsync(
                    DriverBuilders.Reserve(d2, Guid.NewGuid(), r, 0)));
            });

            var results = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));
            Assert.Single(results, x => x.Outcome is ReserveDriverOutcome.Reserved);
            var conflict = Assert.Single(
                results, x => x.Outcome is ReserveDriverOutcome.DifferentReservationConflict);
            Assert.Equal("reservation-identity-unique",
                ((ReserveDriverOutcome.DifferentReservationConflict)conflict.Outcome).Reason);
            Assert.DoesNotContain(results.Select(x => x.Outcome),
                o => o is ReserveDriverOutcome.ReplaySuccess);

            var winner = results.Single(x => x.Outcome is ReserveDriverOutcome.Reserved);
            var loser = results.Single(x => x.Outcome is ReserveDriverOutcome.DifferentReservationConflict);

            var winnerHistory = await DriverSeed.LoadHistoryAsync(options, r);
            Assert.NotNull(winnerHistory);
            Assert.Equal(winner.Driver, winnerHistory.DriverId);

            var loserRow = await DriverSeed.LoadAsync(options, loser.Driver);
            Assert.NotNull(loserRow);
            Assert.Equal(DriverRowStatuses.Available, loserRow.Status);
            Assert.Equal(0, loserRow.Version);
            Assert.Null(loserRow.ReservationId);
        }
    }
}
