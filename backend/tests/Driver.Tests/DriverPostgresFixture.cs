using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace Driver.Tests;

// Shared PostgreSQL container for all W6 Driver integration tests.
// One container per test run (not per test): tests use disjoint deterministic
// driver ids and xUnit serializes collection members.
[CollectionDefinition(Name)]
public sealed class DriverPostgresCollection : ICollectionFixture<DriverPostgresFixture>
{
    public const string Name = "driver-postgres";
}

public sealed class DriverPostgresFixture : IAsyncLifetime
{
    // Tracks the project's PostgreSQL major line (compose postgres:18.6);
    // never `latest`. Credentials are ephemeral test-only values for the
    // throwaway container, not real secrets.
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("driver_db")
        .WithUsername("driver_app")
        .WithPassword("driver-test-only")
        // N=100 contention needs 100 concurrent server sessions plus
        // fixture/probe connections; the image default max_connections=100
        // is a test-capacity setting, not a product claim. Same pinned
        // image, only the session cap changes. (The image entrypoint
        // already prepends `postgres`, so only flags are passed here.)
        .WithCommand("-c", "max_connections=300")
        .Build();

    public string ConnectionString => ResolveTestHost(_container.GetConnectionString());

    // Environment-only Testcontainers override for runs inside the SDK
    // container (no host SDK): the mapped port is reachable via the host
    // gateway, while CI on the host uses the default Testcontainers
    // connection string. Mirrors the REDIS_TEST_HOST convention.
    internal static string ResolveTestHost(string connectionString)
    {
        var host = Environment.GetEnvironmentVariable("POSTGRES_TEST_HOST");
        if (string.IsNullOrWhiteSpace(host))
            return connectionString;
        var builder = new Npgsql.NpgsqlConnectionStringBuilder(connectionString) { Host = host };
        return builder.ConnectionString;
    }

    // Testcontainers StartAsync blocks until the container is ready
    // (postgres readiness probe). No sleeps or manual retry loops here.
    // Then explicitly migrate the shared database once: production never
    // auto-migrates, but tests own their schema (Trip W3 / Matching W5
    // pattern).
    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        await using var db = new DriverDbContext(PgOptions());
        await db.Database.MigrateAsync();
    }

    public async Task DisposeAsync() => await _container.DisposeAsync();

    public DbContextOptions<DriverDbContext> PgOptions(string? connectionString = null) =>
        new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql((connectionString ?? ConnectionString) + ";Maximum Pool Size=200;Timeout=30;Command Timeout=30")
            .Options;
}

/// <summary>
/// Manual <see cref="TimeProvider"/> for W6 tests: no clock package, no
/// wall-clock dependence. One frozen instant per scenario.
/// </summary>
public sealed class ManualTimeProvider : TimeProvider
{
    private DateTimeOffset _now;

    public ManualTimeProvider(DateTimeOffset now)
    {
        _now = now;
    }

    public void Advance(TimeSpan delta) => _now = _now.Add(delta);

    public override DateTimeOffset GetUtcNow() => _now;
}

public static class DriverBuilders
{
    public static readonly DateTimeOffset T0 = new(2026, 10, 9, 12, 0, 0, TimeSpan.Zero);

    public static ManualTimeProvider Clock() => new(T0);

    public static Application.IDriverReservationProjection DeferredProjection() =>
        new Application.DeferredDriverReservationProjection();

    public static Application.ReserveDriverService Service(
        DbContextOptions<DriverDbContext> options,
        TimeProvider? clock = null,
        Application.IDriverReservationProjection? projection = null) => new(
            options,
            clock ?? Clock(),
            projection ?? DeferredProjection());

    public static Application.ReserveDriverRequest Reserve(
        string driverId,
        Guid tripId,
        Guid reservationId,
        int expectedVersion) => new(driverId, tripId, reservationId, expectedVersion);

    public static Application.ReleaseDriverService ReleaseService(
        DbContextOptions<DriverDbContext> options,
        TimeProvider? clock = null,
        Application.IDriverReservationProjection? projection = null) => new(
            options,
            clock ?? Clock(),
            projection ?? DeferredProjection());

    public static Application.ReleaseDriverRequest Release(
        string driverId,
        Guid tripId,
        Guid reservationId,
        string? reason = null) => new(driverId, tripId, reservationId, reason);

    public static Application.GoOfflineService GoOfflineService(
        DbContextOptions<DriverDbContext> options,
        TimeProvider? clock = null,
        Application.IDriverReservationProjection? projection = null) => new(
            options,
            clock ?? Clock(),
            projection ?? DeferredProjection());

    public static Application.GoOfflineRequest GoOffline(string driverId, int expectedVersion) =>
        new(driverId, expectedVersion);

    public static Application.QueryReservationOutcomeService QueryService(
        DbContextOptions<DriverDbContext> options) => new(options);

    public static Application.QueryReservationOutcomeRequest Query(
        string driverId,
        Guid tripId,
        Guid reservationId) => new(driverId, tripId, reservationId);
}

