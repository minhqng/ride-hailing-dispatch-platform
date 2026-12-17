using StackExchange.Redis;
using Testcontainers.Redis;

namespace Matching.Tests;

public sealed class MatchingRedisFixture : IAsyncLifetime
{
    private readonly RedisContainer _container = new RedisBuilder("redis:8.10.2").Build();

    public ConnectionMultiplexer Mux { get; private set; } = null!;
    public IDatabase Db { get; private set; } = null!;

    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        Mux = await ConnectAsync(_container);
        Db = Mux.GetDatabase();
    }

    public static Task<ConnectionMultiplexer> ConnectAsync(RedisContainer container)
    {
        var host = Environment.GetEnvironmentVariable("REDIS_TEST_HOST");
        var endpoint = host is null
            ? container.GetConnectionString()
            : $"{host}:{container.GetMappedPublicPort(6379)}";
        return ConnectionMultiplexer.ConnectAsync($"{endpoint},allowAdmin=true");
    }

    public Task DisposeAsync()
    {
        Mux.Dispose();
        return _container.DisposeAsync().AsTask();
    }

    public Task FlushAsync() => Db.ExecuteAsync("FLUSHALL");
}

[CollectionDefinition("MatchingRedis")]
public sealed class MatchingRedisCollection : ICollectionFixture<MatchingRedisFixture>;
