using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

// Real-PostgreSQL decision-matrix proofs for guarded ReleaseDriver
// (§15…§21, §24): exact release, wrong-R/T fencing, replay exactly-once,
// stale-release ABA classification, reason handling, outage taxonomy. The
// final authoritative DB state (driver row + history row) is the oracle.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReleaseDriverServiceTests
{
    private readonly DriverPostgresFixture _pg;

    public ReleaseDriverServiceTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    [Fact]
    public async Task ExactRelease_TransitionsAndCompletesHistoryAtomically()
    {
        var options = PgOptions();
        const string driverId = "W7-REL-D1";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 4, r, t);

        var svc = DriverBuilders.ReleaseService(options);
        var outcome = await svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r, "rejected"));

        var released = Assert.IsType<ReleaseDriverOutcome.Released>(outcome);
        Assert.Equal(5, released.Version);
        Assert.Equal(ReservationProjectionResult.Deferred, released.Projection.Result);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(5, row.Version);
        Assert.Null(row.ReservationId);
        Assert.Null(row.ReservedTripId);

        var history = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(history);
        Assert.Equal(driverId, history.DriverId);
        Assert.Equal(t, history.TripId);
        Assert.NotNull(history.ReleasedAt);
        Assert.Equal("rejected", history.ReleaseReason);
        Assert.True(history.ReleasedAt.Value >= history.ReservedAt);
    }

    [Fact]
    public async Task ReleaseReplay_NoSecondMutationOrHistoryUpdate()
    {
        var options = PgOptions();
        const string driverId = "W7-REL-D2";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 2, r, t);

        var svc = DriverBuilders.ReleaseService(options);
        var first = await svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r));
        Assert.IsType<ReleaseDriverOutcome.Released>(first);

        var before = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(before);
        Assert.NotNull(before.ReleasedAt);

        // Retry carries the same identities: replay, version frozen at v+1.
        var second = await svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r));
        var replay = Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(second);
        Assert.Equal(3, replay.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(3, row.Version);
        Assert.Equal(DriverRowStatuses.Available, row.Status);

        var after = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(after);
        Assert.Equal(before.ReleasedAt, after.ReleasedAt);
        Assert.Equal("released", after.ReleaseReason);
    }

    [Fact]
    public async Task ReleaseReplay_AfterRestart_FromDurableHistory()
    {
        // A replay after process restart: a FRESH service instance with no
        // memory still converges from the durable database (P21 slice).
        var options = PgOptions();
        const string driverId = "W7-REL-D3";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

        var first = DriverBuilders.ReleaseService(options);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await first.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));

        var reconstructed = DriverBuilders.ReleaseService(options);
        var replay = Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(
            await reconstructed.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
        Assert.Equal(1, replay.Version);
    }

    [Fact]
    public async Task ReleaseWrongReservation_NeverFreesCurrent()
    {
        var options = PgOptions();
        const string driverId = "W7-REL-D4";
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 6, r1, t1);

        var svc = DriverBuilders.ReleaseService(options);
        var outcome = await svc.ReleaseAsync(
            DriverBuilders.Release(driverId, t1, Guid.NewGuid()));
        var conflict = Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(outcome);
        Assert.Equal("stale-reservation", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(6, row.Version);
        Assert.Equal(r1, row.ReservationId);
    }

    [Fact]
    public async Task ReleaseSameReservationWrongTrip_NeverFreesCurrent()
    {
        var options = PgOptions();
        const string driverId = "W7-REL-D5";
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 1, r1, t1);

        var svc = DriverBuilders.ReleaseService(options);
        var outcome = await svc.ReleaseAsync(
            DriverBuilders.Release(driverId, Guid.NewGuid(), r1));
        var conflict = Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(outcome);
        Assert.Equal("trip-mismatch", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(r1, row.ReservationId);
        Assert.Equal(1, row.Version);
    }

    [Fact]
    public async Task ReleaseOnAvailableWithoutHistory_IsNotApplicable()
    {
        var options = PgOptions();
        const string driverId = "W7-REL-D6";
        await DriverSeed.SeedAvailableAsync(options, driverId, 3);

        var svc = DriverBuilders.ReleaseService(options);
        var outcome = await svc.ReleaseAsync(
            DriverBuilders.Release(driverId, Guid.NewGuid(), Guid.NewGuid()));
        var na = Assert.IsType<ReleaseDriverOutcome.NotApplicable>(outcome);
        Assert.Equal("not-reserved", na.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(3, row.Version);
    }

    [Fact]
    public async Task ReleaseMissingDriver_ReturnsNotFound()
    {
        var svc = DriverBuilders.ReleaseService(PgOptions());
        Assert.IsType<ReleaseDriverOutcome.NotFound>(await svc.ReleaseAsync(
            DriverBuilders.Release("W7-REL-MISSING", Guid.NewGuid(), Guid.NewGuid())));
    }

    [Fact]
    public async Task ReleaseContradictoryHistory_StaysLoud()
    {
        // Current RESERVED(R,T) but history already released: contradictory
        // durable truth. Loud InvalidOperationException, no commit, no
        // auto-heal.
        var options = PgOptions();
        const string driverId = "W7-REL-D7";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 1, r, t);
        await using (var db = new DriverDbContext(options))
        {
            // Backdate reserved_at first: the frozen seed instant (T0) can
            // lie ahead of the container clock, and released_at must not
            // precede reserved_at (CK_history_released_order).
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE driver_reservation_history SET reserved_at = now() - interval '1 hour' " +
                "WHERE reservation_id = {0}", r);
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE driver_reservation_history SET released_at = now(), release_reason = 'released' " +
                "WHERE reservation_id = {0}", r);
        }

        var svc = DriverBuilders.ReleaseService(options);
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            svc.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
    }

    [Fact]
    public async Task CallerCancellation_PropagatesOCE()
    {
        var svc = DriverBuilders.ReleaseService(PgOptions());
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            svc.ReleaseAsync(
                DriverBuilders.Release("W7-REL-CANCEL", Guid.NewGuid(), Guid.NewGuid()),
                cts.Token));
    }

    [Fact]
    public async Task DatabaseOutage_ReturnsDependencyUnavailable()
    {
        var deadCs = new NpgsqlConnectionStringBuilder(_pg.ConnectionString)
        {
            Port = 1,
        }.ConnectionString;
        var options = new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql(deadCs + ";Timeout=5;Command Timeout=5")
            .Options;

        var release = DriverBuilders.ReleaseService(options);
        var relOutcome = await release.ReleaseAsync(
            DriverBuilders.Release("W7-REL-OUT", Guid.NewGuid(), Guid.NewGuid()));
        Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(relOutcome);

        var offline = DriverBuilders.GoOfflineService(options);
        var offOutcome = await offline.GoOfflineAsync(DriverBuilders.GoOffline("W7-REL-OUT", 0));
        Assert.IsType<GoOfflineOutcome.DependencyUnavailable>(offOutcome);

        var query = DriverBuilders.QueryService(options);
        var qOutcome = await query.QueryAsync(
            DriverBuilders.Query("W7-REL-OUT", Guid.NewGuid(), Guid.NewGuid()));
        Assert.IsType<QueryReservationOutcome.DependencyUnavailable>(qOutcome);
    }
}
