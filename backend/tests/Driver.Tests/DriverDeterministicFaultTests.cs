using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverDeterministicFaultTests(DriverPostgresFixture pg)
{
    [Fact]
    public void Fault_activation_is_confined_to_test_assembly()
    {
        var production = typeof(ReserveDriverService).Assembly;
        Assert.NotEqual(production, typeof(DriverCommitFault).Assembly);
        Assert.Null(production.GetType(typeof(DriverCommitFault).FullName!));
        Assert.DoesNotContain(production.GetTypes(), type => type.Name == nameof(DriverFaultPoint));
        Assert.Single(typeof(ReserveDriverService).GetConstructors());
        Assert.Single(typeof(ReleaseDriverService).GetConstructors());
    }

    private static bool IsRelease(DriverFaultPoint point) => point is
        DriverFaultPoint.BeforeReleaseCommit or DriverFaultPoint.AfterReleaseCommitBeforeResponse;
    private static bool IsBefore(DriverFaultPoint point) => point is
        DriverFaultPoint.BeforeReserveCommit or DriverFaultPoint.BeforeReleaseCommit;

    private async Task<object> ExecuteAsync(DriverFaultIdentity id, bool release,
        DbContextOptions<DriverDbContext> options, CancellationToken ct = default)
    {
        if (release) return await DriverBuilders.ReleaseService(options).ReleaseAsync(
            DriverBuilders.Release(id.DriverId, id.TripId, id.ReservationId, "rescue"), ct);
        return await DriverBuilders.Service(options).ReserveAsync(
            DriverBuilders.Reserve(id.DriverId, id.TripId, id.ReservationId, 0), ct);
    }

    private async Task<DriverFaultIdentity> SeedAsync(bool release)
    {
        var id = new DriverFaultIdentity("fault-" + Guid.NewGuid().ToString("N"), Guid.NewGuid(), Guid.NewGuid());
        if (release) await DriverSeed.SeedReservedAsync(pg.PgOptions(), id.DriverId, 0, id.ReservationId, id.TripId);
        else await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id.DriverId, 0);
        return id;
    }

    private DbContextOptions<DriverDbContext> WithFault(DriverCommitFault fault) =>
        new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions()).AddInterceptors(fault).Options;

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)]
    public async Task Exact_operation_pauses_resumes_and_default_options_are_unaffected(int value)
    {
        var point = (DriverFaultPoint)value;
        var id = await SeedAsync(IsRelease(point));
        using var fault = new DriverCommitFault(point, id);
        using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var operation = ExecuteAsync(id, IsRelease(point), WithFault(fault), bounded.Token);
        try
        {
            await fault.Entered;
            Assert.Equal("Driver." + point, fault.Name);
            Assert.Equal(id, fault.Identity);
            Assert.False(operation.IsCompleted);
            // A different D/T/R using ordinary options does not enter this gate.
            var unrelated = await SeedAsync(IsRelease(point));
            await ExecuteAsync(unrelated, IsRelease(point), WithFault(fault), bounded.Token);
            var defaultId = await SeedAsync(IsRelease(point));
            await ExecuteAsync(defaultId, IsRelease(point), pg.PgOptions(), bounded.Token);
            var visible = await DriverSeed.LoadAsync(pg.PgOptions(), id.DriverId, bounded.Token);
            Assert.Equal(IsBefore(point) ? 0 : 1, visible!.Version);
        }
        finally { fault.Resume(); await operation; }
        await AssertTruthAsync(id, IsRelease(point), committed: true);
    }

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)]
    public async Task Caller_cancellation_unwinds_gate_preserving_commit_boundary(int value)
    {
        var point = (DriverFaultPoint)value;
        var id = await SeedAsync(IsRelease(point));
        using var fault = new DriverCommitFault(point, id);
        using var cancellation = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var operation = ExecuteAsync(id, IsRelease(point), WithFault(fault), cancellation.Token);
        try
        {
            await fault.Entered;
            cancellation.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => operation);
        }
        finally
        {
            cancellation.Cancel();
            fault.Resume();
            try { await operation; }
            catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
        }
        await AssertTruthAsync(id, IsRelease(point), !IsBefore(point));
        // The connection and lock are usable after unwinding.
        await ExecuteAsync(id, IsRelease(point), pg.PgOptions());
    }

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)]
    public async Task Deadline_failure_is_unknown_and_history_reconciles_actual_commit(int value)
    {
        var point = (DriverFaultPoint)value;
        var id = await SeedAsync(IsRelease(point));
        using var fault = new DriverCommitFault(point, id) { Deadline = TimeSpan.FromMilliseconds(100) };
        var operation = ExecuteAsync(id, IsRelease(point), WithFault(fault));
        object result;
        try
        {
            await fault.Entered;
            result = await operation.WaitAsync(TimeSpan.FromSeconds(15));
        }
        finally { fault.Resume(); await operation; }
        if (IsRelease(point)) Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(result);
        else Assert.IsType<ReserveDriverOutcome.DependencyUnavailable>(result);
        await AssertTruthAsync(id, IsRelease(point), !IsBefore(point));
    }

    private async Task AssertTruthAsync(DriverFaultIdentity id, bool release, bool committed)
    {
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(x => x.DriverId == id.DriverId);
        Assert.Equal(committed ? 1 : 0, row.Version);
        Assert.Equal(release == committed ? DriverRowStatuses.Available : DriverRowStatuses.Reserved, row.Status);
        var history = await db.ReservationHistory.SingleOrDefaultAsync(x => x.ReservationId == id.ReservationId);
        var query = await DriverBuilders.QueryService(pg.PgOptions()).QueryAsync(
            DriverBuilders.Query(id.DriverId, id.TripId, id.ReservationId));
        if (release && committed)
        {
            Assert.NotNull(history!.ReleasedAt);
            Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(query);
        }
        else if (release || committed)
        {
            Assert.Null(history!.ReleasedAt);
            Assert.Equal(id.ReservationId, row.ReservationId);
            Assert.Equal(id.TripId, row.ReservedTripId);
            Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(query);
        }
        else
        {
            Assert.Null(history);
            Assert.IsType<QueryReservationOutcome.NotObserved>(query);
        }
        Assert.Equal(committed ? 1 : 0, await db.Outbox.CountAsync(x => x.DriverId == id.DriverId));
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task Confirmed_commit_response_loss_reconciles_and_retries_original_identity(bool release)
    {
        var id = await SeedAsync(release);
        using var fault = new DriverCommitFault(release ? DriverFaultPoint.AfterReleaseCommitBeforeResponse
            : DriverFaultPoint.AfterReserveCommitBeforeResponse, id)
        {
            Failure = new NpgsqlException("Test transport lost confirmed commit response", new IOException("Response suppressed")),
        };
        var operation = ExecuteAsync(id, release, WithFault(fault));
        try
        {
            await fault.Entered;
            // Prove the database commit while the response is still withheld.
            await AssertTruthAsync(id, release, committed: true);
        }
        finally { fault.Resume(); await operation; }
        var unknown = await operation;
        if (release) Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(unknown);
        else Assert.IsType<ReserveDriverOutcome.DependencyUnavailable>(unknown);
        var replay = await ExecuteAsync(id, release, pg.PgOptions());
        if (release) Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(replay);
        else Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(replay);
        await AssertTruthAsync(id, release, committed: true);
    }

    private async Task WaitForBlockedAsync(string application)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        await using var probe = new NpgsqlConnection(pg.ConnectionString);
        await probe.OpenAsync(deadline.Token);
        while (true)
        {
            await using var command = new NpgsqlCommand(
                "SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE application_name = $1 AND cardinality(pg_blocking_pids(pid)) > 0)", probe);
            command.Parameters.AddWithValue(application);
            if ((bool)(await command.ExecuteScalarAsync(deadline.Token))!) return;
            await Task.Yield();
        }
    }

    [Theory]
    [InlineData(false, "reserve")] [InlineData(false, "offline")] [InlineData(false, "query")]
    [InlineData(true, "reserve")] [InlineData(true, "release")] [InlineData(true, "query")]
    public async Task Commit_lock_forces_contender_to_observe_committed_owner(bool release, string contender)
    {
        var id = await SeedAsync(release);
        using var fault = new DriverCommitFault(release ? DriverFaultPoint.BeforeReleaseCommit : DriverFaultPoint.BeforeReserveCommit, id);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var winner = ExecuteAsync(id, release, WithFault(fault), deadline.Token);
        Task<object>? loser = null;
        try
        {
            await fault.Entered;
            var app = "contender-" + Guid.NewGuid().ToString("N");
            var options = pg.PgOptions(pg.ConnectionString + ";Application Name=" + app);
            loser = ContendAsync();
            async Task<object> ContendAsync()
            {
                if (contender == "reserve") return await DriverBuilders.Service(options).ReserveAsync(
                    DriverBuilders.Reserve(id.DriverId, Guid.NewGuid(), Guid.NewGuid(), release ? 1 : 0), deadline.Token);
                if (contender == "offline") return await DriverBuilders.GoOfflineService(options).GoOfflineAsync(
                    DriverBuilders.GoOffline(id.DriverId, 0), deadline.Token);
                if (contender == "release") return await ExecuteAsync(id, true, options, deadline.Token);
                return await DriverBuilders.QueryService(options).QueryAsync(
                    DriverBuilders.Query(id.DriverId, id.TripId, id.ReservationId), deadline.Token);
            }
            await WaitForBlockedAsync(app);
            Assert.False(loser.IsCompleted);
        }
        finally { fault.Resume(); await Task.WhenAll(loser is null ? [winner] : new Task[] { winner, loser }); }
        var outcome = await loser!;
        if (contender == "reserve")
        {
            if (release) Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
            else Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome);
        }
        else if (contender == "release") Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(outcome);
        else if (contender == "query")
        {
            if (release) Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(outcome);
            else Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(outcome);
        }
        else Assert.IsType<GoOfflineOutcome.NotAvailable>(outcome);
        var row = await DriverSeed.LoadAsync(pg.PgOptions(), id.DriverId);
        Assert.Equal(release && contender == "reserve" ? 2 : 1, row!.Version);
    }

    [Fact]
    public async Task Delayed_exact_release_waits_for_new_reserve_and_cannot_change_its_lineage()
    {
        var old = await SeedAsync(true);
        await ExecuteAsync(old, true, pg.PgOptions());
        var current = new DriverFaultIdentity(old.DriverId, Guid.NewGuid(), Guid.NewGuid());
        using var fault = new DriverCommitFault(DriverFaultPoint.BeforeReserveCommit, current);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var reserve = DriverBuilders.Service(WithFault(fault)).ReserveAsync(
            DriverBuilders.Reserve(current.DriverId, current.TripId, current.ReservationId, 1), deadline.Token);
        Task<object>? stale = null;
        try
        {
            await fault.Entered;
            var app = "stale-" + Guid.NewGuid().ToString("N");
            stale = ExecuteAsync(old, true, pg.PgOptions(pg.ConnectionString + ";Application Name=" + app), deadline.Token);
            await WaitForBlockedAsync(app);
        }
        finally { fault.Resume(); await Task.WhenAll(stale is null ? [reserve] : new Task[] { reserve, stale }); }
        Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(await stale!);
        Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(
            await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(DriverBuilders.Reserve(old.DriverId, old.TripId, old.ReservationId, 0)));
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(x => x.DriverId == current.DriverId);
        Assert.Equal(2, row.Version);
        Assert.Equal(current.ReservationId, row.ReservationId);
        Assert.Equal(current.TripId, row.ReservedTripId);
        Assert.NotNull((await db.ReservationHistory.SingleAsync(x => x.ReservationId == old.ReservationId)).ReleasedAt);
        Assert.Null((await db.ReservationHistory.SingleAsync(x => x.ReservationId == current.ReservationId)).ReleasedAt);
        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(await DriverBuilders.QueryService(pg.PgOptions()).QueryAsync(
            DriverBuilders.Query(old.DriverId, old.TripId, old.ReservationId)));
        Assert.Equal(1, await db.Outbox.CountAsync(x => x.ReservationId == old.ReservationId));
        Assert.Equal(1, await db.Outbox.CountAsync(x => x.ReservationId == current.ReservationId));
    }
}
