using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class ReservationAtomicityTests
{
    private readonly DriverPostgresFixture _pg;

    public ReservationAtomicityTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    private async Task WithTemporaryCheckAsync(string name, string predicate, Func<Task> body)
    {
        // NOT VALID: existing seeded rows are untouched; only NEW writes are
        // guarded — exactly the fault to inject.
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var add = new NpgsqlCommand(
                $"ALTER TABLE drivers ADD CONSTRAINT \"{name}\" CHECK ({predicate}) NOT VALID", admin);
            await add.ExecuteNonQueryAsync();
        }

        try
        {
            await body();
        }
        finally
        {
            await using var admin = new NpgsqlConnection(_pg.ConnectionString);
            await admin.OpenAsync();
            await using var drop = new NpgsqlCommand(
                $"ALTER TABLE drivers DROP CONSTRAINT \"{name}\"", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    private async Task WithTemporaryHistoryCheckAsync(string name, string predicate, Func<Task> body)
    {
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var add = new NpgsqlCommand(
                $"ALTER TABLE driver_reservation_history ADD CONSTRAINT \"{name}\" CHECK ({predicate}) NOT VALID", admin);
            await add.ExecuteNonQueryAsync();
        }

        try
        {
            await body();
        }
        finally
        {
            await using var admin = new NpgsqlConnection(_pg.ConnectionString);
            await admin.OpenAsync();
            await using var drop = new NpgsqlCommand(
                $"ALTER TABLE driver_reservation_history DROP CONSTRAINT \"{name}\"", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    [Fact]
    public async Task Reserve_DriverUpdateFails_HistoryRolledBack()
    {
        var options = PgOptions();
        const string driverId = "W7-ATOM-R1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var r = Guid.NewGuid();
        var t = Guid.NewGuid();

        await WithTemporaryCheckAsync(
            "ck_w7_test_block_reserve",
            $"driver_id <> '{driverId}'",
            async () =>
            {
                var svc = DriverBuilders.Service(options);
                var ex = await Assert.ThrowsAsync<PostgresException>(() =>
                    svc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));
                Assert.Equal("23514", ex.SqlState);
            });

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(0, row.Version);
        Assert.Null(await DriverSeed.LoadHistoryAsync(options, r));
    }

    [Fact]
    public async Task Reserve_HistoryInsertFails_DriverUntouched()
    {
        var options = PgOptions();
        const string proverDriver = "W7-ATOM-R2A";
        const string loserDriver = "W7-ATOM-R2B";
        await DriverSeed.SeedAvailableAsync(options, proverDriver, 0);
        await DriverSeed.SeedAvailableAsync(options, loserDriver, 0);

        var r = Guid.NewGuid();
        var loserTrip = Guid.NewGuid();

        await using var prover = new NpgsqlConnection(_pg.ConnectionString);
        await prover.OpenAsync();
        await using (var begin = new NpgsqlCommand("BEGIN ISOLATION LEVEL READ COMMITTED", prover))
            await begin.ExecuteNonQueryAsync();
        await using (var insert = new NpgsqlCommand(
            "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
            "reserved_at, released_at, release_reason, version_at_reserve) " +
            "VALUES ($1, $2, $3, now(), NULL, NULL, 1)", prover))
        {
            insert.Parameters.AddWithValue(r);
            insert.Parameters.AddWithValue(proverDriver);
            insert.Parameters.AddWithValue(Guid.NewGuid());
            Assert.Equal(1, await insert.ExecuteNonQueryAsync());
        }

        var svc = DriverBuilders.Service(options);
        var loserTask = svc.ReserveAsync(DriverBuilders.Reserve(loserDriver, loserTrip, r, 0));

        await using (var commit = new NpgsqlCommand("COMMIT", prover))
            await commit.ExecuteNonQueryAsync();

        var outcome = await loserTask.WaitAsync(TimeSpan.FromSeconds(60));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(outcome);
        Assert.Equal("reservation-identity-unique", conflict.Reason);

        var loserRow = await DriverSeed.LoadAsync(options, loserDriver);
        Assert.NotNull(loserRow);
        Assert.Equal(DriverRowStatuses.Available, loserRow.Status);
        Assert.Equal(0, loserRow.Version);
        Assert.Null(loserRow.ReservationId);
    }

    [Fact]
    public async Task Release_HistoryUpdateFails_DriverRolledBack()
    {
        // Driver UPDATE would succeed, but the history completion violates a
        // temporary CHECK → rollback: the driver must remain RESERVED(R,T).
        var options = PgOptions();
        const string driverId = "W7-ATOM-REL";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

        await WithTemporaryHistoryCheckAsync(
            "ck_w7_test_block_release",
            "released_at IS NULL",
            async () =>
            {
                var svc = DriverBuilders.ReleaseService(options);
                var ex = await Assert.ThrowsAsync<PostgresException>(() =>
                    svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
                Assert.Equal("23514", ex.SqlState);
            });

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(0, row.Version);
        Assert.Equal(r, row.ReservationId);

        var history = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(history);
        Assert.Null(history.ReleasedAt);
    }

    [Fact]
    public async Task Release_DriverUpdateFails_HistoryRolledBack()
    {
        // Mirror: history completion would succeed, driver UPDATE blocked →
        // history must stay active.
        var options = PgOptions();
        const string driverId = "W7-ATOM-REL2";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

        await WithTemporaryCheckAsync(
            "ck_w7_test_block_rel2",
            $"driver_id <> '{driverId}'",
            async () =>
            {
                var svc = DriverBuilders.ReleaseService(options);
                var ex = await Assert.ThrowsAsync<PostgresException>(() =>
                    svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
                Assert.Equal("23514", ex.SqlState);
            });

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(0, row.Version);

        var history = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(history);
        Assert.Null(history.ReleasedAt);
    }
}
