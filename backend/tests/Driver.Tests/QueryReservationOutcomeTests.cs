using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

// Real-PostgreSQL proofs for the read-only reservation lookup (§§30–34):
// current vs historical ownership, other-owner, contradictory identity,
// outage taxonomy. NOT_OBSERVED non-terminal race proof lives in
// NotObservedRaceTests. No lookup ever mutates.
[Collection(DriverPostgresCollection.Name)]
public sealed class QueryReservationOutcomeTests
{
    private readonly DriverPostgresFixture _pg;

    public QueryReservationOutcomeTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    [Fact]
    public async Task CurrentOwnership_ReturnsCurrentlyOwned()
    {
        var options = PgOptions();
        const string driverId = "W7-Q-D1";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 3, r, t);

        var svc = DriverBuilders.QueryService(options);
        var outcome = await svc.QueryAsync(DriverBuilders.Query(driverId, t, r));
        var owned = Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(outcome);
        Assert.Equal(3, owned.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(3, row.Version);
    }

    [Fact]
    public async Task ReleasedReservation_ReturnsHistoricallyReleased()
    {
        var options = PgOptions();
        const string driverId = "W7-Q-D2";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

        var release = DriverBuilders.ReleaseService(options);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));

        var svc = DriverBuilders.QueryService(options);
        var outcome = await svc.QueryAsync(DriverBuilders.Query(driverId, t, r));
        var historical = Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(outcome);
        Assert.True(historical.ReleasedAt > DateTime.MinValue);
    }

    [Fact]
    public async Task ReleasedThenReReserved_OldLookupHistorical_NewLookupCurrent()
    {
        // R1 released, R2 current: lookup R1 → historical; lookup R2 →
        // current. The old identity never shadows the new owner.
        var options = PgOptions();
        const string driverId = "W7-Q-D3";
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

        var svc = DriverBuilders.QueryService(options);
        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(
            await svc.QueryAsync(DriverBuilders.Query(driverId, t1, r1)));
        var current = Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(
            await svc.QueryAsync(DriverBuilders.Query(driverId, t2, r2)));
        Assert.Equal(2, current.Version);
    }

    [Fact]
    public async Task OtherCurrentOwner_ReturnsCurrentlyOwnedByOther()
    {
        var options = PgOptions();
        const string driverId = "W7-Q-D4";
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r1, t1);

        var svc = DriverBuilders.QueryService(options);
        var outcome = await svc.QueryAsync(
            DriverBuilders.Query(driverId, Guid.NewGuid(), Guid.NewGuid()));
        var other = Assert.IsType<QueryReservationOutcome.CurrentlyOwnedByOther>(outcome);
        Assert.Equal("RESERVED", other.Status);
        Assert.Equal(r1, other.CurrentReservationId);
        Assert.Equal(t1, other.CurrentTripId);
    }

    [Fact]
    public async Task SameReservationWrongDriverOrTrip_ReturnsContradictory_NeverSuccess()
    {
        var options = PgOptions();
        const string driverId = "W7-Q-D5";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);

        var svc = DriverBuilders.QueryService(options);

        var wrongDriver = await svc.QueryAsync(DriverBuilders.Query("W7-Q-OTHER", t, r));
        Assert.IsType<QueryReservationOutcome.ContradictoryIdentity>(wrongDriver);

        var wrongTrip = await svc.QueryAsync(DriverBuilders.Query(driverId, Guid.NewGuid(), r));
        Assert.IsType<QueryReservationOutcome.ContradictoryIdentity>(wrongTrip);
    }

    [Fact]
    public async Task UnknownReservation_ReturnsNotObserved_NonTerminal()
    {
        var options = PgOptions();
        const string driverId = "W7-Q-D6";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var unknownR = Guid.NewGuid();
        var svc = DriverBuilders.QueryService(options);
        var outcome = await svc.QueryAsync(
            DriverBuilders.Query(driverId, Guid.NewGuid(), unknownR));
        var absent = Assert.IsType<QueryReservationOutcome.NotObserved>(outcome);
        Assert.Equal(driverId, absent.DriverId);

        // The lookup wrote nothing: version frozen, no history for R.
        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(0, row.Version);
        Assert.Null(await DriverSeed.LoadHistoryAsync(options, unknownR));
    }

    [Fact]
    public async Task CallerCancellation_PropagatesOCE()
    {
        var svc = DriverBuilders.QueryService(PgOptions());
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            svc.QueryAsync(
                DriverBuilders.Query("W7-Q-CANCEL", Guid.NewGuid(), Guid.NewGuid()),
                cts.Token));
    }
}
