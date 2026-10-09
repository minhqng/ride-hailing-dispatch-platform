using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using StackExchange.Redis;
using Testcontainers.Redis;

namespace Driver.Tests;

// Stale-Redis adversarial proof (W6 §21): Redis is derived discovery only,
// never reservation authority. Seed DB RESERVED(R1/T1, v+1) with Redis stale
// at AVAILABLE(v); both the conflicting attempt and the original replay must
// be decided from the authoritative DB row alone.
[Collection(DriverPostgresCollection.Name)]
public sealed class StaleRedisProofTests : IAsyncLifetime
{
    private readonly DriverPostgresFixture _pg;
    private readonly RedisContainer _redis = new RedisBuilder("redis:8.10.2").Build();
    private ConnectionMultiplexer _mux = null!;
    private DriverProjectionUpdater _updater = null!;

    public StaleRedisProofTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    public async Task InitializeAsync()
    {
        await _redis.StartAsync();
        _mux = await RedisTestHost.ConnectAsync(_redis);
        _updater = new DriverProjectionUpdater(_mux, new DriverProjectionRedisOptions());
        await _updater.EnsureFunctionAsync();
    }

    public async Task DisposeAsync()
    {
        _mux.Dispose();
        await _redis.DisposeAsync();
    }

    private static LocationSample FreshLocation() => new(
        MessageId: "W6-STALE-MSG-1",
        DeviceSessionId: "W6-STALE-SESS",
        SequenceNo: 20,
        CapturedAt: DriverBuilders.T0.UtcDateTime,
        Lat: 10.7620,
        Lon: 106.6820,
        AccuracyMeters: 5);

    [Fact]
    public async Task StaleRedisAvailable_DoesNotCreateSecondOwner_AndOriginalReplays()
    {
        var options = _pg.PgOptions();
        const string driverId = "W6-STALE-D1";
        const int initialVersion = 5;
        await DriverSeed.SeedAvailableAsync(options, driverId, initialVersion);

        // Redis sees AVAILABLE at v (fresh projection at that time).
        var projected = await _updater.UpdateAsync(
            driverId, DriverStatus.Available, initialVersion, FreshLocation());
        Assert.Equal(ProjectionResult.Applied, projected.Result);

        // Authoritative DB moves to RESERVED(R1/T1, v+1). Redis is now stale
        // and is deliberately NOT refreshed — the adversarial condition.
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        var svc = DriverBuilders.Service(options);
        var first = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, t1, r1, initialVersion));
        Assert.IsType<ReserveDriverOutcome.Reserved>(first);

        // Adversarial attempt against the stale view: must conflict from DB
        // truth, leaving R1/T1 and the version untouched.
        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        var attack = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, t2, r2, initialVersion));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(attack);
        Assert.Equal("different-reservation", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(r1, row.ReservationId);
        Assert.Equal(t1, row.ReservedTripId);
        Assert.Equal(initialVersion + 1, row.Version);

        // Same original replays with the ORIGINAL observed version — version
        // still unchanged, still no second owner.
        var replayOutcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, t1, r1, initialVersion));
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(replayOutcome);
        Assert.Equal(initialVersion + 1, replay.Version);

        var after = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(after);
        Assert.Equal(initialVersion + 1, after.Version);
        Assert.Equal(r1, after.ReservationId);
    }
}

