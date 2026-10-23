using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using System.Data.Common;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class ReservationDecisionTests(DriverPostgresFixture fixture)
{
    [Fact]
    public async Task SchemaRollbackCannotErasePermanentRejectionFence()
    {
        // This test targets the rejection guard. Other suites' outgoing intents
        // must not cause a newer migration guard to intercept its downgrade.
        var connection = new NpgsqlConnectionStringBuilder(fixture.ConnectionString)
        {
            Database = "rejection_rollback_" + Guid.NewGuid().ToString("N"),
        };
        await using (var admin = new NpgsqlConnection(fixture.ConnectionString))
        {
            await admin.OpenAsync();
            await using var create = new NpgsqlCommand($"CREATE DATABASE \"{connection.Database}\"", admin);
            await create.ExecuteNonQueryAsync();
        }
        var options = fixture.PgOptions(connection.ConnectionString);
        await using (var setup = new DriverDbContext(options))
            await setup.Database.MigrateAsync();
        var request = new ReserveDriverRequest("missing-" + Guid.NewGuid().ToString("N"), Guid.NewGuid(), Guid.NewGuid(), 0);
        var service = new ReserveDriverService(options, TimeProvider.System, new DeferredDriverReservationProjection());
        var original = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await service.ReserveAsync(request));
        await using var db = new DriverDbContext(options);
        // W10 adds a second down-migration epoch. EF otherwise commits the W10
        // downgrade before the W9 guard rejects, leaving an intermediate schema.
        // An ambient transaction makes the rejected downgrade atomic and proves
        // that the guard preserves the entire current schema.
        await using var transaction = await db.Database.BeginTransactionAsync();
        var error = await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>()
            .MigrateAsync("20261019090000_AddDriverSessionRecovery"));
        await transaction.RollbackAsync();
        Assert.Contains("permanent reservation rejection fences", error.MessageText);
        Assert.Equal(original, await service.ReserveAsync(request));
        Assert.IsType<QueryReservationOutcome.DefinitivelyRejected>(await new QueryReservationOutcomeService(options)
            .QueryAsync(new(request.DriverId, request.TripId, request.ReservationId)));
    }

    private sealed class PausedCommit : DbTransactionInterceptor
    {
        internal TaskCompletionSource<int> Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource Continue { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public override async ValueTask<InterceptionResult> TransactionCommittingAsync(DbTransaction transaction,
            TransactionEventData eventData, InterceptionResult result, CancellationToken cancellationToken = default)
        {
            Entered.TrySetResult(((NpgsqlConnection)transaction.Connection!).ProcessID);
            await Continue.Task.WaitAsync(cancellationToken);
            return result;
        }
    }

    [Fact]
    public async Task QueryWaitsForInFlightRejection_ThenObservesCommittedDecision()
    {
        var pause = new PausedCommit();
        var options = new DbContextOptionsBuilder<DriverDbContext>(fixture.PgOptions()).AddInterceptors(pause).Options;
        var request = new ReserveDriverRequest("missing-" + Guid.NewGuid().ToString("N"), Guid.NewGuid(), Guid.NewGuid(), 0);
        using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var reserve = new ReserveDriverService(options, TimeProvider.System, new DeferredDriverReservationProjection())
            .ReserveAsync(request, bounded.Token);
        var writerPid = await pause.Entered.Task.WaitAsync(bounded.Token);
        var query = new QueryReservationOutcomeService(fixture.PgOptions()).QueryAsync(
            new(request.DriverId, request.TripId, request.ReservationId), bounded.Token);
        try
        {
            await using var connection = new NpgsqlConnection(fixture.ConnectionString);
            await connection.OpenAsync(bounded.Token);
            while (true)
            {
                await using var command = new NpgsqlCommand(
                    "SELECT count(*) FROM pg_stat_activity WHERE @writer = ANY(pg_blocking_pids(pid))", connection);
                command.Parameters.AddWithValue("writer", writerPid);
                if ((long)(await command.ExecuteScalarAsync(bounded.Token))! > 0) break;
                await Task.Yield();
            }
            Assert.False(query.IsCompleted);
        }
        finally { pause.Continue.TrySetResult(); }
        Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await reserve);
        var result = Assert.IsType<QueryReservationOutcome.DefinitivelyRejected>(await query);
        Assert.Equal(request.ReservationId, result.ReservationId);
        Assert.Equal(request.ExpectedVersion, result.ExpectedVersion);
    }

    [Theory]
    [InlineData("UPDATE driver_reservation_decisions SET reason = 'changed' WHERE reservation_id = @reservation")]
    [InlineData("DELETE FROM driver_reservation_decisions WHERE reservation_id = @reservation")]
    public async Task DurableRejection_CannotBeUpdatedOrDeleted(string sql)
    {
        var request = new ReserveDriverRequest("missing-" + Guid.NewGuid().ToString("N"), Guid.NewGuid(), Guid.NewGuid(), 0);
        var service = new ReserveDriverService(fixture.PgOptions(), TimeProvider.System, new DeferredDriverReservationProjection());
        var original = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await service.ReserveAsync(request));
        await using (var conn = new NpgsqlConnection(fixture.ConnectionString))
        {
            await conn.OpenAsync();
            await using var command = new NpgsqlCommand(sql, conn);
            command.Parameters.AddWithValue("reservation", request.ReservationId);
            var error = await Assert.ThrowsAsync<PostgresException>(async () => await command.ExecuteNonQueryAsync());
            Assert.Equal(PostgresErrorCodes.CheckViolation, error.SqlState);
        }
        Assert.Equal(original, await service.ReserveAsync(request));
        await using var db = new DriverDbContext(fixture.PgOptions());
        Assert.False(await db.ReservationHistory.AnyAsync(h => h.ReservationId == request.ReservationId));
        Assert.False(await db.Drivers.AnyAsync(d => d.DriverId == request.DriverId));
    }
}

