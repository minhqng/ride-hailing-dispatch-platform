extern alias DriverSvc;

using DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace DriverMatching.Integration;

/// <summary>Test-only Driver authority for the shared Driver→Matching proof.</summary>
public sealed class SharedPostgresHost : IAsyncLifetime
{
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("driver_db")
        .WithUsername("driver_app")
        .WithPassword("driver-test-only")
        .Build();

    public string ConnectionString { get; private set; } = string.Empty;

    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        ConnectionString = ResolveTestHost(_container.GetConnectionString());
        await using var db = new DriverDbContext(Options());
        await db.Database.MigrateAsync();
    }

    public async Task SeedOfflineAsync(string driverId)
    {
        await using var db = new DriverDbContext(Options());
        db.Drivers.Add(DriverRecord.Create(
            driverId,
            DriverRowStatuses.Offline,
            version: 0,
            reservationId: null,
            reservedTripId: null,
            nowUtc: DateTime.UtcNow));
        await db.SaveChangesAsync();
    }

    public Task DisposeAsync() => _container.DisposeAsync().AsTask();

    private DbContextOptions<DriverDbContext> Options() => new DbContextOptionsBuilder<DriverDbContext>()
        .UseNpgsql(ConnectionString)
        .Options;

    private static string ResolveTestHost(string connectionString)
    {
        var host = Environment.GetEnvironmentVariable("POSTGRES_TEST_HOST");
        if (string.IsNullOrWhiteSpace(host))
            return connectionString;
        var builder = new Npgsql.NpgsqlConnectionStringBuilder(connectionString) { Host = host };
        return builder.ConnectionString;
    }
}
