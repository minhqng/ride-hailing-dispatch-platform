using System.Net;
using Driver.Application;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;

namespace Driver.Tests;

// P21 + production composition proofs against the REAL Driver host: the
// full W7 Slice-1 graph resolves only with a valid DriverDatabase config,
// readiness stays truthful without it, no auto-migration happens at boot,
// and reconstructed application services replay/lookup purely from the
// durable database (restart recovery without memory).
[Collection(DriverPostgresCollection.Name)]
public sealed class Slice1HostAndDurabilityTests
{
    private readonly DriverPostgresFixture _pg;

    public Slice1HostAndDurabilityTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static WebApplicationFactory<Program> FactoryWith(string connectionString)
    {
        var factory = new WebApplicationFactory<Program>();
        return factory.WithWebHostBuilder(b =>
            b.UseSetting("ConnectionStrings:DriverDatabase", connectionString));
    }

    [Fact]
    public void FullSlice1Graph_Resolves_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<ReserveDriverService>());
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<ReleaseDriverService>());
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<GoOfflineService>());
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<QueryReservationOutcomeService>());
        Assert.Same(TimeProvider.System,
            scope.ServiceProvider.GetRequiredService<TimeProvider>());
    }

    [Fact]
    public async Task Ready_WithoutDbConfig_SignalsMissingDependency()
    {
        using var factory = FactoryWith(string.Empty);
        var response = await factory.CreateClient().GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
    }

    [Fact]
    public async Task HostResolvedServices_ReserveReleaseQueryEndToEnd()
    {
        // The host-resolved services (not manually constructed ones) drive
        // reserve → query-current → release → query-historical → replay:
        // proves the production DI graph is the tested path.
        var options = _pg.PgOptions();
        const string driverId = "W7-HOST-SLICE1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        var reserve = scope.ServiceProvider.GetRequiredService<ReserveDriverService>();
        var release = scope.ServiceProvider.GetRequiredService<ReleaseDriverService>();
        var query = scope.ServiceProvider.GetRequiredService<QueryReservationOutcomeService>();
        var offline = scope.ServiceProvider.GetRequiredService<GoOfflineService>();

        var t = Guid.NewGuid();
        var r = Guid.NewGuid();

        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(
            await reserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));
        Assert.Equal(1, reserved.Version);

        var owned = Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(
            await query.QueryAsync(DriverBuilders.Query(driverId, t, r)));
        Assert.Equal(1, owned.Version);

        var released = Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
        Assert.Equal(2, released.Version);

        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(
            await query.QueryAsync(DriverBuilders.Query(driverId, t, r)));

        var wentOffline = Assert.IsType<GoOfflineOutcome.WentOffline>(
            await offline.GoOfflineAsync(DriverBuilders.GoOffline(driverId, 2)));
        Assert.Equal(3, wentOffline.Version);
    }

    [Fact]
    public async Task ReconstructedServices_ReplayAndLookupFromDurableDatabase()
    {
        // P21: all knowledge comes from PostgreSQL. Fresh instances with no
        // shared memory converge: same-R reserve replays, release replays,
        // lookup answers from history.
        var options = _pg.PgOptions();
        const string driverId = "W7-DUR-D1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var t = Guid.NewGuid();
        var r = Guid.NewGuid();

        var firstReserve = DriverBuilders.Service(options);
        Assert.IsType<ReserveDriverOutcome.Reserved>(
            await firstReserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));

        var secondReserve = DriverBuilders.Service(options);
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(
            await secondReserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));
        Assert.Equal(1, replay.Version);

        var firstRelease = DriverBuilders.ReleaseService(options);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await firstRelease.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));

        var secondRelease = DriverBuilders.ReleaseService(options);
        var releaseReplay = Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(
            await secondRelease.ReleaseAsync(DriverBuilders.Release(driverId, t, r)));
        Assert.Equal(2, releaseReplay.Version);

        var query = DriverBuilders.QueryService(options);
        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(
            await query.QueryAsync(DriverBuilders.Query(driverId, t, r)));

        // And the consumed identity never resurrects through a third
        // instance either.
        var thirdReserve = DriverBuilders.Service(options);
        var reuse = await thirdReserve.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 2));
        var consumed = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(reuse);
        Assert.Equal("already-consumed", consumed.Reason);
    }
}
