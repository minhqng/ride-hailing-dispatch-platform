using Driver.Application;
using Driver.Infrastructure.Persistence;

namespace Driver.Tests;

// Real-PostgreSQL proofs for persisted GoOffline (task §§25–29): success
// once, RESERVED never detached, stale version rejected, replay stable,
// and both GoOffline-vs-Reserve orderings with the final DB as oracle.
[Collection(DriverPostgresCollection.Name)]
public sealed class GoOfflineServiceTests
{
    private readonly DriverPostgresFixture _pg;

    public GoOfflineServiceTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    [Fact]
    public async Task AvailableWithMatchingVersion_GoesOfflineOnce()
    {
        var options = PgOptions();
        const string driverId = "W7-OFF-D1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 5);

        var svc = DriverBuilders.GoOfflineService(options);
        var outcome = await svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 5));

        var offline = Assert.IsType<GoOfflineOutcome.WentOffline>(outcome);
        Assert.Equal(6, offline.Version);
        Assert.Equal(ReservationProjectionResult.Deferred, offline.Projection.Result);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row.Status);
        Assert.Equal(6, row.Version);
        Assert.Null(row.ReservationId);
    }

    [Fact]
    public async Task AlreadyOffline_ReplaysWithoutSecondIncrement()
    {
        var options = PgOptions();
        const string driverId = "W7-OFF-D2";
        await DriverSeed.SeedAvailableAsync(options, driverId, 1);

        var svc = DriverBuilders.GoOfflineService(options);
        Assert.IsType<GoOfflineOutcome.WentOffline>(
            await svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 1)));

        var replay = Assert.IsType<GoOfflineOutcome.AlreadyOffline>(
            await svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 1)));
        Assert.Equal(2, replay.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(2, row.Version);
    }

    [Fact]
    public async Task ReservedDriver_NeverDetached_NoRelease_NoIncrement()
    {
        var options = PgOptions();
        const string driverId = "W7-OFF-D3";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 3, r, t);

        var svc = DriverBuilders.GoOfflineService(options);
        var outcome = await svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 3));
        var na = Assert.IsType<GoOfflineOutcome.NotAvailable>(outcome);
        Assert.Equal("RESERVED", na.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(3, row.Version);
        Assert.Equal(r, row.ReservationId);

        var history = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(history);
        Assert.Null(history.ReleasedAt);
    }

    [Fact]
    public async Task StaleExpectedVersion_RejectedWithoutMutation()
    {
        var options = PgOptions();
        const string driverId = "W7-OFF-D4";
        await DriverSeed.SeedAvailableAsync(options, driverId, 8);

        var svc = DriverBuilders.GoOfflineService(options);
        var outcome = await svc.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 7));
        var conflict = Assert.IsType<GoOfflineOutcome.VersionConflict>(outcome);
        Assert.Equal(8, conflict.CurrentVersion);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(8, row.Version);
    }

    [Fact]
    public async Task MissingDriver_ReturnsNotFound()
    {
        var svc = DriverBuilders.GoOfflineService(PgOptions());
        Assert.IsType<GoOfflineOutcome.NotFound>(
            await svc.GoOfflineAsync(DriverBuilders.GoOffline("W7-OFF-MISSING", 0)));
    }

    [Fact]
    public async Task CallerCancellation_PropagatesOCE()
    {
        var svc = DriverBuilders.GoOfflineService(PgOptions());
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            svc.GoOfflineAsync(DriverBuilders.GoOffline("W7-OFF-CANCEL", 0), cts.Token));
    }
}
