using Testcontainers.PostgreSql;
using Xunit;

namespace Trip.Tests.Integration;

// Shared PostgreSQL container for all Trip integration tests. One container
// per test run (not per test): database lifecycle is explicit, tests use
// disjoint deterministic keys, and xUnit serializes collection members.
[CollectionDefinition(Name)]
public sealed class TripDatabaseCollection : ICollectionFixture<TripPostgresFixture>
{
    public const string Name = "trip-postgres";
}

public sealed class TripPostgresFixture : IAsyncLifetime
{
    // Tracks the project's PostgreSQL major line (compose postgres:18.6);
    // never `latest`. Credentials are ephemeral test-only values for the
    // throwaway container, not real secrets.
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("trip_db")
        .WithUsername("trip_app")
        .WithPassword("trip-test-only")
        .Build();

    public string ConnectionString => _container.GetConnectionString();

    // Testcontainers StartAsync blocks until the container is ready
    // (postgres readiness probe). No sleeps or manual retry loops here.
    public async Task InitializeAsync() => await _container.StartAsync().ConfigureAwait(false);

    public async Task DisposeAsync() => await _container.DisposeAsync().ConfigureAwait(false);
}
