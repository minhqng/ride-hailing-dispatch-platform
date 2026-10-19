using Driver.Application;
using Driver.Infrastructure.Persistence;
using Npgsql;

namespace Driver.Tests;

// Real-PostgreSQL GoOffline-vs-Reserve arbitration (B-W07-01, docs/01
// §6.5): both orders via deterministic lock gates plus true races ×3. One
// legal transition wins; the other conflicts. Final DB is the oracle.
[Collection(DriverPostgresCollection.Name)]
public sealed class GoOfflineReserveRaceTests
{
    private readonly DriverPostgresFixture _pg;

    public GoOfflineReserveRaceTests(DriverPostgresFixture pg)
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

    private static async Task<NpgsqlConnection> BeginHoldingLockAsync(
        string connectionString,
        string driverId)
    {
        var conn = new NpgsqlConnection(connectionString);
        await conn.OpenAsync();
        await using (var begin = new NpgsqlCommand("BEGIN ISOLATION LEVEL READ COMMITTED", conn))
            await begin.ExecuteNonQueryAsync();
        await using (var grab = new NpgsqlCommand(
            "SELECT driver_id FROM drivers WHERE driver_id = $1 FOR UPDATE", conn))
        {
            grab.Parameters.AddWithValue(driverId);
            await grab.ExecuteScalarAsync();
        }

        return conn;
    }

    [Fact]
    public async Task GoOfflineWinsFirst_ReserveConflicts_NoHistoryNoOwnership()
    {
        // Deterministic gate: holder commits OFFLINE v+1 while the production
        // Reserve path waits in FOR UPDATE. Reserve must observe the
        // post-commit row and conflict — never steal, never write history.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-OFFW-D-{run}";
            await DriverSeed.SeedAvailableAsync(options, driverId, 2);

            var r = Guid.NewGuid();
            var t = Guid.NewGuid();

            await using var holder = await BeginHoldingLockAsync(_pg.ConnectionString, driverId);
            var svc = DriverBuilders.Service(options);
            var reserveTask = svc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 2));

            await WaitForLockWaiterAsync(_pg.ConnectionString, TimeSpan.FromSeconds(30));

            await using (var offline = new NpgsqlCommand(
                "UPDATE drivers SET status = 'OFFLINE', version = 3, updated_at = now() " +
                "WHERE driver_id = $1", holder))
            {
                offline.Parameters.AddWithValue(driverId);
                Assert.Equal(1, await offline.ExecuteNonQueryAsync());
            }

            await using (var commit = new NpgsqlCommand("COMMIT", holder))
                await commit.ExecuteNonQueryAsync();

            var outcome = await reserveTask.WaitAsync(TimeSpan.FromSeconds(60));
            var na = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome);
            Assert.Equal("not-available:OFFLINE", na.Reason);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Offline, row.Status);
            Assert.Equal(3, row.Version);
            Assert.Null(await DriverSeed.LoadHistoryAsync(options, r));
        }
    }

    [Fact]
    public async Task ReserveWinsFirst_GoOfflineConflicts_NoDetach()
    {
        // Mirror gate: holder commits RESERVED(R,T) + REQUIRED history while
        // the production GoOffline path waits. GoOffline must observe the
        // post-commit row and refuse — no detachment, no release, no second
        // increment.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-RESW-D-{run}";
            await DriverSeed.SeedAvailableAsync(options, driverId, 2);

            var r = Guid.NewGuid();
            var t = Guid.NewGuid();

            await using var holder = await BeginHoldingLockAsync(_pg.ConnectionString, driverId);
            var svc = DriverBuilders.GoOfflineService(options);
            var offlineTask = svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 2));

            await WaitForLockWaiterAsync(_pg.ConnectionString, TimeSpan.FromSeconds(30));

            await using (var reserve = new NpgsqlCommand(
                "UPDATE drivers SET status = 'RESERVED', reservation_id = $1, reserved_trip_id = $2, " +
                "version = 3, updated_at = now() WHERE driver_id = $3", holder))
            {
                reserve.Parameters.AddWithValue(r);
                reserve.Parameters.AddWithValue(t);
                reserve.Parameters.AddWithValue(driverId);
                Assert.Equal(1, await reserve.ExecuteNonQueryAsync());
            }

            await using (var history = new NpgsqlCommand(
                "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
                "reserved_at, released_at, release_reason, version_at_reserve) " +
                "VALUES ($1, $2, $3, now(), NULL, NULL, 3)", holder))
            {
                history.Parameters.AddWithValue(r);
                history.Parameters.AddWithValue(driverId);
                history.Parameters.AddWithValue(t);
                Assert.Equal(1, await history.ExecuteNonQueryAsync());
            }

            await using (var commit = new NpgsqlCommand("COMMIT", holder))
                await commit.ExecuteNonQueryAsync();

            var outcome = await offlineTask.WaitAsync(TimeSpan.FromSeconds(60));
            var na = Assert.IsType<GoOfflineOutcome.NotAvailable>(outcome);
            Assert.Equal("RESERVED", na.Reason);

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(3, row.Version);
            Assert.Equal(r, row.ReservationId);
        }
    }

    [Fact]
    public async Task TrueRace_ExactlyOneWinner_LegalLoser()
    {
        // Undetermined timing, determined legality: one winner at v+1, the
        // loser a canonical conflict with no side write. Independent service
        // instances (independent DbContexts/connections) per actor.
        for (var run = 0; run < 3; run++)
        {
            var options = PgOptions();
            var driverId = $"W7-RACE-D-{run}";
            await DriverSeed.SeedAvailableAsync(options, driverId, 0);

            var r = Guid.NewGuid();
            var t = Guid.NewGuid();

            var offlineSvc = DriverBuilders.GoOfflineService(options);
            var reserveSvc = DriverBuilders.Service(options);
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));

            var offlineTask = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await offlineSvc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 0));
            });
            var reserveTask = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await reserveSvc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0));
            });

            var offlineOutcome = await offlineTask.WaitAsync(TimeSpan.FromMinutes(2));
            var reserveOutcome = await reserveTask.WaitAsync(TimeSpan.FromMinutes(2));

            var row = await DriverSeed.LoadAsync(options, driverId);
            Assert.NotNull(row);
            Assert.Equal(1, row.Version);

            if (offlineOutcome is GoOfflineOutcome.WentOffline)
            {
                var na = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(reserveOutcome);
                Assert.Equal("not-available:OFFLINE", na.Reason);
                Assert.Equal(DriverRowStatuses.Offline, row.Status);
                Assert.Null(await DriverSeed.LoadHistoryAsync(options, r));
            }
            else
            {
                var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(reserveOutcome);
                Assert.Equal(r, reserved.ReservationId);
                var notAvail = Assert.IsType<GoOfflineOutcome.NotAvailable>(offlineOutcome);
                Assert.Equal("RESERVED", notAvail.Reason);
                Assert.Equal(DriverRowStatuses.Reserved, row.Status);
                Assert.Equal(r, row.ReservationId);
                Assert.NotNull(await DriverSeed.LoadHistoryAsync(options, r));
            }
        }
    }
}
