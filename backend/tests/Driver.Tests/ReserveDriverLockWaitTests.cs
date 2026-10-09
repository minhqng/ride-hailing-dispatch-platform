using Driver.Application;
using Driver.Infrastructure.Persistence;
using Npgsql;

namespace Driver.Tests;

// Deterministic post-lock evidence (§26): actor A locks AVAILABLE v and
// holds before commit; actor B (the REAL production service path) must wait
// in FOR UPDATE and then decide on the UPDATED row — never on a stale
// AVAILABLE observation. Lock-waiting is observed via pg_locks (bounded
// polling for a desired lock state), never via timing thresholds on the
// business outcome.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReserveDriverLockWaitTests
{
    private readonly DriverPostgresFixture _pg;

    public ReserveDriverLockWaitTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static async Task WaitForLockWaiterAsync(string adminConnectionString, TimeSpan timeout)
    {
        // Poll until some session is waiting on a lock — proof that B is
        // blocked inside FOR UPDATE. Note: a blocked SELECT ... FOR UPDATE
        // waits on the holder's transaction id (locktype transactionid,
        // relation NULL), NOT on the table relation, so the probe counts
        // any ungranted lock. The collection is xUnit-serialized and this
        // test holds exactly one other session, so any waiter is B. Bounded
        // polling for an observable lock state; the business assertions
        // that follow carry no timing thresholds.
        var deadline = DateTime.UtcNow + timeout;
        while (DateTime.UtcNow < deadline)
        {
            await using var probe = new NpgsqlConnection(adminConnectionString);
            await probe.OpenAsync();
            await using var cmd = new NpgsqlCommand(
                "SELECT count(*) FROM pg_locks WHERE NOT granted",
                probe);
            var waiting = (long)(await cmd.ExecuteScalarAsync())!;
            if (waiting >= 1)
                return;
            await Task.Delay(25);
        }

        throw new TimeoutException("Lock waiter never appeared; B did not block as required.");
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
    public async Task LoserWithNewReservation_SeesPostCommitRowAsConflict()
    {
        var options = _pg.PgOptions();
        const string driverId = "W6-LOCK-D1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 2);

        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();

        // A grabs the row lock and holds it before committing.
        await using var holder = await BeginHoldingLockAsync(_pg.ConnectionString, driverId);

        var svc = DriverBuilders.Service(options);
        var bTask = svc.ReserveAsync(DriverBuilders.Reserve(driverId, t2, r2, 2));

        // Deterministic proof that B is waiting inside FOR UPDATE.
        await WaitForLockWaiterAsync(_pg.ConnectionString, TimeSpan.FromSeconds(30));

        // A reserves R1 and commits while B waits. W7 Slice 1: the holder
        // writes the REQUIRED history row in the same out-of-band
        // transaction, so the committed state is a valid migrated W7
        // database (current RESERVED + active history). Business assertions
        // below are unchanged W6 assertions.
        await using (var reserve = new NpgsqlCommand(
            "UPDATE drivers SET status = 'RESERVED', reservation_id = $1, reserved_trip_id = $2, " +
            "version = 3, updated_at = now() WHERE driver_id = $3", holder))
        {
            reserve.Parameters.AddWithValue(r1);
            reserve.Parameters.AddWithValue(t1);
            reserve.Parameters.AddWithValue(driverId);
            Assert.Equal(1, await reserve.ExecuteNonQueryAsync());
        }

        await using (var history = new NpgsqlCommand(
            "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
            "reserved_at, released_at, release_reason, version_at_reserve) " +
            "VALUES ($1, $2, $3, now(), NULL, NULL, 3)", holder))
        {
            history.Parameters.AddWithValue(r1);
            history.Parameters.AddWithValue(driverId);
            history.Parameters.AddWithValue(t1);
            Assert.Equal(1, await history.ExecuteNonQueryAsync());
        }

        await using (var commit = new NpgsqlCommand("COMMIT", holder))
            await commit.ExecuteNonQueryAsync();

        // B now acquires the UPDATED row: RESERVED R1 at v+1 → conflict for R2.
        var outcome = await bTask.WaitAsync(TimeSpan.FromSeconds(60));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(outcome);
        Assert.Equal("different-reservation", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(r1, row.ReservationId);
        Assert.Equal(t1, row.ReservedTripId);
        Assert.Equal(3, row.Version);
    }

    [Fact]
    public async Task LoserWithSameReservation_SeesPostCommitRowAsReplay()
    {
        var options = _pg.PgOptions();
        const string driverId = "W6-LOCK-D2";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();

        await using var holder = await BeginHoldingLockAsync(_pg.ConnectionString, driverId);

        var svc = DriverBuilders.Service(options);
        var bTask = svc.ReserveAsync(DriverBuilders.Reserve(driverId, t1, r1, 0));

        await WaitForLockWaiterAsync(_pg.ConnectionString, TimeSpan.FromSeconds(30));

        // W7 Slice 1: same valid-migrated-DB adjustment as above.
        await using (var reserve = new NpgsqlCommand(
            "UPDATE drivers SET status = 'RESERVED', reservation_id = $1, reserved_trip_id = $2, " +
            "version = 1, updated_at = now() WHERE driver_id = $3", holder))
        {
            reserve.Parameters.AddWithValue(r1);
            reserve.Parameters.AddWithValue(t1);
            reserve.Parameters.AddWithValue(driverId);
            Assert.Equal(1, await reserve.ExecuteNonQueryAsync());
        }

        await using (var history = new NpgsqlCommand(
            "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
            "reserved_at, released_at, release_reason, version_at_reserve) " +
            "VALUES ($1, $2, $3, now(), NULL, NULL, 1)", holder))
        {
            history.Parameters.AddWithValue(r1);
            history.Parameters.AddWithValue(driverId);
            history.Parameters.AddWithValue(t1);
            Assert.Equal(1, await history.ExecuteNonQueryAsync());
        }

        await using (var commit = new NpgsqlCommand("COMMIT", holder))
            await commit.ExecuteNonQueryAsync();

        // B acquires the UPDATED row: already owned by same (R1,T1) →
        // ReplaySuccess with no second increment.
        var outcome = await bTask.WaitAsync(TimeSpan.FromSeconds(60));
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(outcome);
        Assert.Equal(1, replay.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(1, row.Version);
        Assert.Equal(r1, row.ReservationId);
    }
}

