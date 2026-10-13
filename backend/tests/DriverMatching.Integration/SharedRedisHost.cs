extern alias DriverSvc;

using DriverSvc::Driver.Infrastructure;
using StackExchange.Redis;
using Testcontainers.Redis;

namespace DriverMatching.Integration;

// One shared real-Redis container for the Driver→Matching proof. Both the
// Driver HTTP host (via SharedDriverApiFactory) and the production Matching
// CandidateDiscoveryAdapter use this same multiplexer: no manually seeded
// replacement candidate, same Driver identity/session throughout.
public sealed class SharedRedisHost : IAsyncLifetime
{
    private readonly RedisContainer _container = new RedisBuilder("redis:8.10.2").Build();

    public ConnectionMultiplexer Mux { get; private set; } = null!;
    public IDatabase Db { get; private set; } = null!;

    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        var host = Environment.GetEnvironmentVariable("REDIS_TEST_HOST");
        var endpoint = host is null
            ? _container.GetConnectionString()
            : $"{host}:{_container.GetMappedPublicPort(6379)}";
        Mux = await ConnectionMultiplexer.ConnectAsync($"{endpoint},allowAdmin=true");
        Db = Mux.GetDatabase();
        var updater = new DriverProjectionUpdater(Mux, new DriverProjectionRedisOptions());
        var loaded = await updater.EnsureFunctionAsync();
        Assert.True(loaded);
    }

    public async Task DisposeAsync()
    {
        Mux.Dispose();
        await _container.DisposeAsync();
    }

    public Task FlushAsync() => Db.ExecuteAsync("FLUSHALL");

    public string MetaKey(string driverId) => RedisProjectionFunction.MetaKey(driverId);
    public string GeoKey => RedisProjectionFunction.CandidatesGeoKey;
}
