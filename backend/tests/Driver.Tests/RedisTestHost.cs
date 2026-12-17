using Driver.Infrastructure;
using StackExchange.Redis;
using Testcontainers.Redis;

namespace Driver.Tests;

public sealed class RedisTestHost : IAsyncLifetime
{
    private readonly RedisContainer _container = new RedisBuilder("redis:8.10.2").Build();

    public ConnectionMultiplexer Mux { get; private set; } = null!;
    public IDatabase Db { get; private set; } = null!;
    public DriverProjectionUpdater Updater { get; private set; } = null!;

    public string MetaKey(string driverId) => RedisProjectionFunction.MetaKey(driverId);
    public string GeoKey => RedisProjectionFunction.CandidatesGeoKey;

    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        Mux = await ConnectAsync(_container);
        Db = Mux.GetDatabase();
        Updater = new DriverProjectionUpdater(Mux, new DriverProjectionRedisOptions());
        var loaded = await Updater.EnsureFunctionAsync();
        Assert.True(loaded);
    }

    public static Task<ConnectionMultiplexer> ConnectAsync(RedisContainer container)
    {
        var host = Environment.GetEnvironmentVariable("REDIS_TEST_HOST");
        var endpoint = host is null
            ? container.GetConnectionString()
            : $"{host}:{container.GetMappedPublicPort(6379)}";
        // allowAdmin is test-only: the suite resets database state via FLUSHALL.
        return ConnectionMultiplexer.ConnectAsync($"{endpoint},allowAdmin=true");
    }

    public async Task DisposeAsync()
    {
        Mux.Dispose();
        await _container.DisposeAsync();
    }

    public Task FlushAsync() => Db.ExecuteAsync("FLUSHALL");
}
