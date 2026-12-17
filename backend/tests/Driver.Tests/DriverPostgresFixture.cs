using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace Driver.Tests;

[CollectionDefinition(Name)]
public sealed class DriverPostgresCollection : ICollectionFixture<DriverPostgresFixture>
{
    public const string Name = "driver-postgres";
}

public sealed class DriverPostgresFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("driver_db")
        .WithUsername("driver_app")
        .WithPassword("driver-test-only")
        .WithCommand("-c", "max_connections=300")
        .Build();

    public string ConnectionString => ResolveTestHost(_container.GetConnectionString());

    internal static string ResolveTestHost(string connectionString)
    {
        var host = Environment.GetEnvironmentVariable("POSTGRES_TEST_HOST");
        if (string.IsNullOrWhiteSpace(host))
            return connectionString;
        var builder = new Npgsql.NpgsqlConnectionStringBuilder(connectionString) { Host = host };
        return builder.ConnectionString;
    }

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

