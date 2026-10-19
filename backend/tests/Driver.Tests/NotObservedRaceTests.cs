using Driver.Application;
using Driver.Infrastructure.Persistence;
using Npgsql;

namespace Driver.Tests;

// Outcome queries serialize with in-flight Driver mutations. A query made
// before any reserve may still return nonterminal NOT_OBSERVED. A blocked
// query observes the final committed ownership/release, never false absence.
[Collection(DriverPostgresCollection.Name)]
public sealed class NotObservedRaceTests
{
    private readonly DriverPostgresFixture _pg;

    public NotObservedRaceTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static async Task<NpgsqlConnection> BeginAsync(string connectionString)
    {
        var conn = new NpgsqlConnection(connectionString);
        await conn.OpenAsync();
        await using (var begin = new NpgsqlCommand("BEGIN ISOLATION LEVEL READ COMMITTED", conn))
            await begin.ExecuteNonQueryAsync();
        return conn;
    }

    private async Task WaitForBlockedQueryAsync(int writerPid)
    {
        using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        await using var probe = new NpgsqlConnection(_pg.ConnectionString);
        await probe.OpenAsync(bounded.Token);
        while (true)
        {
            await using var command = new NpgsqlCommand(
                "SELECT count(*) FROM pg_stat_activity WHERE @writer = ANY(pg_blocking_pids(pid))", probe);
            command.Parameters.AddWithValue("writer", writerPid);
            if ((long)(await command.ExecuteScalarAsync(bounded.Token))! > 0) return;
            await Task.Yield();
        }
    }

    [Fact]
    public async Task QueryDuringUncommittedReserve_WaitsThenObservesOwned()
    {
        for (var run = 0; run < 3; run++)
        {
            var options = _pg.PgOptions();
            var driverId = $"W7-NOBS-D-{run}";
            await DriverSeed.SeedAvailableAsync(options, driverId, 0);

            var r = Guid.NewGuid();
            var t = Guid.NewGuid();
            var query = DriverBuilders.QueryService(options);
            Assert.IsType<QueryReservationOutcome.NotObserved>(
                await query.QueryAsync(DriverBuilders.Query(driverId, t, r)));

            // Transaction A: full W7 reserve (history INSERT + driver UPDATE)
            // staged but NOT committed — the in-flight window.
            await using var writer = await BeginAsync(_pg.ConnectionString);
            await using (var insert = new NpgsqlCommand(
                "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
                "reserved_at, released_at, release_reason, version_at_reserve) " +
                "VALUES ($1, $2, $3, now(), NULL, NULL, 1)", writer))
            {
                insert.Parameters.AddWithValue(r);
                insert.Parameters.AddWithValue(driverId);
                insert.Parameters.AddWithValue(t);
                Assert.Equal(1, await insert.ExecuteNonQueryAsync());
            }

            await using (var update = new NpgsqlCommand(
                "UPDATE drivers SET status = 'RESERVED', reservation_id = $1, reserved_trip_id = $2, " +
                "version = 1, updated_at = now() WHERE driver_id = $3", writer))
            {
                update.Parameters.AddWithValue(r);
                update.Parameters.AddWithValue(t);
                update.Parameters.AddWithValue(driverId);
                Assert.Equal(1, await update.ExecuteNonQueryAsync());
            }

            var during = query.QueryAsync(DriverBuilders.Query(driverId, t, r));
            try
            {
                await WaitForBlockedQueryAsync(writer.ProcessID);
                Assert.False(during.IsCompleted);
            }
            finally
            {
                await using var commit = new NpgsqlCommand("COMMIT", writer);
                await commit.ExecuteNonQueryAsync();
            }
            Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(await during);

            var after = await query.QueryAsync(DriverBuilders.Query(driverId, t, r));
            var owned = Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(after);
            Assert.Equal(1, owned.Version);
        }
    }

    [Fact]
    public async Task QueryDuringUncommittedRelease_WaitsThenObservesHistorical()
    {
        // Mirror window on the release side: uncommitted release still reads
        // as currently owned; after commit it reads historically released.
        for (var run = 0; run < 3; run++)
        {
            var options = _pg.PgOptions();
            var driverId = $"W7-NOBS-R-{run}";
            var r = Guid.NewGuid();
            var t = Guid.NewGuid();
            await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

            await using var writer = await BeginAsync(_pg.ConnectionString);
            await using (var update = new NpgsqlCommand(
                "UPDATE drivers SET status = 'AVAILABLE', reservation_id = NULL, " +
                "reserved_trip_id = NULL, version = 1, updated_at = now() " +
                "WHERE driver_id = $1", writer))
            {
                update.Parameters.AddWithValue(driverId);
                Assert.Equal(1, await update.ExecuteNonQueryAsync());
            }

            // Backdate first: the frozen seed instant can lie ahead of the
            // container clock, and released_at must not precede reserved_at.
            await using (var backdate = new NpgsqlCommand(
                "UPDATE driver_reservation_history SET reserved_at = now() - interval '1 hour' " +
                "WHERE reservation_id = $1", writer))
            {
                backdate.Parameters.AddWithValue(r);
                Assert.Equal(1, await backdate.ExecuteNonQueryAsync());
            }

            await using (var history = new NpgsqlCommand(
                "UPDATE driver_reservation_history SET released_at = now(), release_reason = 'released' " +
                "WHERE reservation_id = $1 AND released_at IS NULL", writer))
            {
                history.Parameters.AddWithValue(r);
                Assert.Equal(1, await history.ExecuteNonQueryAsync());
            }

            var query = DriverBuilders.QueryService(options);
            var during = query.QueryAsync(DriverBuilders.Query(driverId, t, r));
            try
            {
                await WaitForBlockedQueryAsync(writer.ProcessID);
                Assert.False(during.IsCompleted);
            }
            finally
            {
                await using var commit = new NpgsqlCommand("COMMIT", writer);
                await commit.ExecuteNonQueryAsync();
            }
            Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(await during);

            var after = await query.QueryAsync(DriverBuilders.Query(driverId, t, r));
            Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(after);
        }
    }
}
