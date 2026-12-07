using Driver.Application;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverOutboxDowngradeConcurrencyTests(DriverPostgresFixture pg)
{
    private const string Before = "20261019091000_AddReservationDecisions";
    private const string Current = "20261022020721_AddDriverOutbox";
    private static readonly string[] LockOrder = ["drivers", "driver_reservation_history", "driver_outbox"];

    private async Task<DbContextOptions<DriverDbContext>> Database()
    {
        var cs = new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = "driver_down_" + Guid.NewGuid().ToString("N") };
        await using var admin = new NpgsqlConnection(pg.ConnectionString);
        await admin.OpenAsync();
        await using var create = new NpgsqlCommand($"CREATE DATABASE \"{cs.Database}\"", admin);
        await create.ExecuteNonQueryAsync();
        var options = pg.PgOptions(cs.ConnectionString);
        await using var db = new DriverDbContext(options);
        await db.Database.MigrateAsync();
        return options;
    }

    private static string Connection(DbContextOptions<DriverDbContext> options)
    {
        using var db = new DriverDbContext(options);
        return db.Database.GetConnectionString()!;
    }

    private static DbContextOptions<DriverDbContext> Named(DbContextOptions<DriverDbContext> options,
        string application, Microsoft.EntityFrameworkCore.Diagnostics.IInterceptor? interceptor = null)
    {
        var cs = new NpgsqlConnectionStringBuilder(Connection(options)) { ApplicationName = application };
        var builder = new DbContextOptionsBuilder<DriverDbContext>().UseNpgsql(cs.ConnectionString);
        if (interceptor is not null) builder.AddInterceptors(interceptor);
        return builder.Options;
    }

    private static async Task Down(DbContextOptions<DriverDbContext> options)
    {
        await using var db = new DriverDbContext(options);
        // W10 adds a second down-migration epoch. EF otherwise commits each
        // migration separately, releasing the drain locks before the W9 guard.
        // An ambient transaction makes the whole downgrade one atomic unit.
        await using var transaction = await db.Database.BeginTransactionAsync();
        await db.GetService<IMigrator>().MigrateAsync(Before);
        await transaction.CommitAsync();
    }

    private static async Task<string[]> Catalog(DbContextOptions<DriverDbContext> options)
    {
        await using var db = new DriverDbContext(options);
        var objects = await db.Database.SqlQueryRaw<string>("""
            SELECT 'constraint:' || conname || ':' || pg_get_constraintdef(oid) AS "Value"
            FROM pg_constraint WHERE conrelid IN (SELECT oid FROM pg_class WHERE relname LIKE 'driver%')
            UNION ALL SELECT 'index:' || indexdef FROM pg_indexes WHERE tablename LIKE 'driver%'
            UNION ALL SELECT 'trigger:' || pg_get_triggerdef(oid) FROM pg_trigger
                WHERE NOT tgisinternal AND tgrelid IN (SELECT oid FROM pg_class WHERE relname LIKE 'driver%')
            UNION ALL SELECT 'migration:' || "MigrationId" FROM "__EFMigrationsHistory"
            """).ToArrayAsync();
        return objects.Order().ToArray();
    }

    private static async Task<object> Write(DbContextOptions<DriverDbContext> options, string operation,
        Guid trip, Guid reservation, bool lineage = false) => operation switch
    {
        "offline" => await DriverBuilders.GoOfflineService(options).GoOfflineAsync(new("driver", 0)),
        "reserve" => await DriverBuilders.Service(options).ReserveAsync(new("driver", trip, reservation, 0,
            lineage ? new DriverEventLineage(4, "original-flow", "reserve-command") : null)),
        "release" => await DriverBuilders.ReleaseService(options).ReleaseAsync(new("driver", trip, reservation)),
        _ => throw new ArgumentOutOfRangeException(nameof(operation)),
    };

    private static async Task Seed(DbContextOptions<DriverDbContext> options, string operation, Guid trip, Guid reservation)
    {
        if (operation == "release") await DriverSeed.SeedReservedAsync(options, "driver", 0, reservation, trip);
        else await DriverSeed.SeedAvailableAsync(options, "driver", 0);
    }

    [Theory]
    [InlineData("offline", false)]
    [InlineData("reserve", false)]
    [InlineData("reserve", true)]
    [InlineData("release", false)]
    public async Task CommittedAuthoritativeWriterForcesPostLockGuardRejection(string operation, bool lineage)
    {
        var options = await Database(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        await Seed(options, operation, trip, reservation);
        var originalCatalog = await Catalog(options);
        var pause = new MigrationConcurrencyProbe.PauseWrite();
        var writerOptions = new DbContextOptionsBuilder<DriverDbContext>(options).AddInterceptors(pause).Options;
        var writer = Write(writerOptions, operation, trip, reservation, lineage);
        var writerPid = await pause.Entered.Task.WaitAsync(MigrationConcurrencyProbe.Timeout);
        var app = "driver-down-" + Guid.NewGuid().ToString("N");
        var guard = new MigrationConcurrencyProbe.GuardProbe("driver_outbox", LockOrder);
        var down = Down(Named(options, app, guard));
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), app, "drivers", writerPid, "AccessExclusiveLock");
            Assert.False(guard.Entered.Task.IsCompleted);
            Assert.False(down.IsCompleted);
        }
        finally { pause.Resume.TrySetResult(); }

        var result = await writer;
        if (operation == "offline") Assert.IsType<GoOfflineOutcome.WentOffline>(result);
        else if (operation == "reserve") Assert.IsType<ReserveDriverOutcome.Reserved>(result);
        else Assert.IsType<ReleaseDriverOutcome.Released>(result);
        var error = await Assert.ThrowsAsync<PostgresException>(() => down);
        Assert.Equal(PostgresErrorCodes.RaiseException, error.SqlState);
        Assert.Contains("Outbox data requires explicit fenced rollback", error.MessageText);
        Assert.True(guard.Entered.Task.IsCompletedSuccessfully);
        Assert.Equal(originalCatalog, await Catalog(options));

        // New context/connection after the rejected migration is the durable oracle.
        await using var check = new DriverDbContext(options);
        var driver = await check.Drivers.SingleAsync();
        var intent = await check.Outbox.SingleAsync();
        Assert.Equal(1, driver.Version); Assert.Equal(driver.Version, intent.AggregateVersion);
        Assert.Contains(Current, await check.Database.GetAppliedMigrationsAsync());
        Assert.False(check.Database.HasPendingModelChanges());
        if (operation == "offline")
        {
            Assert.Equal("OFFLINE", driver.Status); Assert.Equal("DriverOffline", intent.MessageType);
            Assert.Empty(await check.ReservationHistory.ToListAsync());
        }
        else
        {
            var history = await check.ReservationHistory.SingleAsync();
            Assert.Equal(reservation, history.ReservationId); Assert.Equal(trip, history.TripId);
            Assert.Equal(reservation, intent.ReservationId); Assert.Equal(trip, intent.TripId);
            Assert.Equal(lineage ? 4 : null, history.MatchingRound);
            Assert.Equal(lineage ? "original-flow" : null, history.CorrelationId);
            Assert.Equal(lineage ? "reserve-command" : null, history.CausationId);
            if (operation == "reserve")
            {
                Assert.Equal("RESERVED", driver.Status); Assert.Null(history.ReleasedAt);
                Assert.Equal("DriverReserved", intent.MessageType);
            }
            else
            {
                Assert.Equal("AVAILABLE", driver.Status); Assert.NotNull(history.ReleasedAt);
                Assert.Equal("released", history.ReleaseReason); Assert.Equal("DriverReservationReleased", intent.MessageType);
            }
        }
    }

    [Theory]
    [InlineData("offline")] [InlineData("reserve")] [InlineData("release")]
    public async Task DowngradeFirstPreventsLaterWriterFromCommittingWithoutItsIntent(string operation)
    {
        var options = await Database(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        await Seed(options, operation, trip, reservation);
        var originalCatalog = await Catalog(options);
        string[] driverBefore, historyBefore;
        // 20261127160000_AddDriverProfile added drivers columns after the
        // downgrade target; strip them from the captured rows exactly the way
        // historyProjection strips the history columns added after it.
        const string driverProjection = "to_jsonb(d) - ARRAY['display_name','vehicle_color','vehicle_model','vehicle_plate']";
        const string historyProjection = "to_jsonb(h) - ARRAY['matching_round','correlation_id','causation_id'," +
            "'started_at','version_at_start','start_expected_version','start_source','start_operation_id'," +
            "'start_correlation_id','start_causation_id','start_lineage_present','start_lineage_round'," +
            "'completed_at','version_at_completion','completion_expected_version','completion_source'," +
            "'completion_operation_id','completion_correlation_id','completion_causation_id'," +
            "'completion_lineage_present','completion_lineage_round']";
        await using (var before = new DriverDbContext(options))
        {
            driverBefore = await before.Database.SqlQueryRaw<string>("SELECT (" + driverProjection + ")::text AS \"Value\" FROM drivers d").ToArrayAsync();
            historyBefore = await before.Database.SqlQueryRaw<string>("SELECT (" + historyProjection + ")::text AS \"Value\" FROM driver_reservation_history h").ToArrayAsync();
        }
        var gate = new MigrationConcurrencyProbe.GuardProbe("driver_outbox", LockOrder, pause: true);
        var down = Down(Named(options, "migration-first", gate));
        var downPid = await gate.Entered.Task.WaitAsync(MigrationConcurrencyProbe.Timeout);
        var app = "writer-" + Guid.NewGuid().ToString("N");
        var writer = Write(Named(options, app), operation, trip, reservation, lineage: true);
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), app, "drivers", downPid, "RowShareLock");
            Assert.False(writer.IsCompleted);
        }
        finally { gate.Resume.TrySetResult(); }
        await down;
        var failure = await Record.ExceptionAsync(() => writer);
        Assert.NotNull(failure);
        var databaseError = failure as PostgresException ?? failure.InnerException as PostgresException;
        Assert.NotNull(databaseError);
        Assert.Contains(databaseError.SqlState, new[] { PostgresErrorCodes.UndefinedTable, PostgresErrorCodes.UndefinedColumn });
        await using var check = new DriverDbContext(options);
        Assert.DoesNotContain(Current, await check.Database.GetAppliedMigrationsAsync());
        Assert.Equal("absent", await check.Database.SqlQueryRaw<string>("SELECT COALESCE(to_regclass('driver_outbox')::text, 'absent') AS \"Value\"").SingleAsync());
        Assert.Equal(driverBefore, await check.Database.SqlQueryRaw<string>("SELECT (" + driverProjection + ")::text AS \"Value\" FROM drivers d").ToArrayAsync());
        Assert.Equal(historyBefore, await check.Database.SqlQueryRaw<string>("SELECT (" + historyProjection + ")::text AS \"Value\" FROM driver_reservation_history h").ToArrayAsync());
        await check.Database.MigrateAsync();
        Assert.Empty(await check.Outbox.ToArrayAsync());
        Assert.Equal(originalCatalog, await Catalog(options));
    }

    [Fact]
    public async Task ConcurrentLineageOnlyCommitCannotBeErasedByHistoryColumnDowngrade()
    {
        var options = await Database(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        await Seed(options, "release", trip, reservation);
        var originalCatalog = await Catalog(options);
        await using var writer = new NpgsqlConnection(Connection(options));
        await writer.OpenAsync(); await using var transaction = await writer.BeginTransactionAsync();
        await using (var update = new NpgsqlCommand("UPDATE driver_reservation_history SET matching_round = 4, correlation_id = 'original-flow', causation_id = 'reserve-command' WHERE reservation_id = $1", writer, transaction))
        {
            update.Parameters.AddWithValue(reservation); Assert.Equal(1, await update.ExecuteNonQueryAsync());
        }
        var app = "lineage-down-" + Guid.NewGuid().ToString("N");
        var guard = new MigrationConcurrencyProbe.GuardProbe("driver_outbox", LockOrder);
        var down = Down(Named(options, app, guard));
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), app, "driver_reservation_history", writer.ProcessID, "AccessExclusiveLock");
            Assert.False(guard.Entered.Task.IsCompleted);
        }
        finally { await transaction.CommitAsync(); }
        await Assert.ThrowsAsync<PostgresException>(() => down);
        Assert.Equal(originalCatalog, await Catalog(options));
        await using var check = new DriverDbContext(options);
        var history = await check.ReservationHistory.SingleAsync();
        Assert.Equal(4, history.MatchingRound); Assert.Equal("original-flow", history.CorrelationId);
        Assert.Equal("reserve-command", history.CausationId); Assert.Null(history.ReleasedAt);
        Assert.Equal(0, (await check.Drivers.SingleAsync()).Version); Assert.Empty(await check.Outbox.ToArrayAsync());
    }
}
