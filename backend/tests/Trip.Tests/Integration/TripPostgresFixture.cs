using Testcontainers.PostgreSql;
using Xunit;

namespace Trip.Tests.Integration;

[CollectionDefinition(Name)]
public sealed class TripDatabaseCollection : ICollectionFixture<TripPostgresFixture>
{
    public const string Name = "trip-postgres";
}

public sealed class TripPostgresFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("trip_db")
        .WithUsername("trip_app")
        .WithPassword("trip-test-only")
        .Build();

    public string ConnectionString => _container.GetConnectionString();

    public async Task InitializeAsync() => await _container.StartAsync().ConfigureAwait(false);

    public async Task DisposeAsync() => await _container.DisposeAsync().ConfigureAwait(false);
}
