extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace DriverMatching.Integration;

[CollectionDefinition(Name)]
public sealed class ReservationReconciliationCollection : ICollectionFixture<ReservationReconciliationFixture>
{
    public const string Name = "reservation-reconciliation";
}

public sealed class ReservationReconciliationFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _matching = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("matching_db").WithUsername("matching_test").WithPassword("ephemeral-test-only").Build();
    private readonly PostgreSqlContainer _driver = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("driver_db").WithUsername("driver_test").WithPassword("ephemeral-test-only").Build();
    public DbContextOptions<MatchingDbContext> MatchingOptions => new DbContextOptionsBuilder<MatchingDbContext>()
        .UseNpgsql(_matching.GetConnectionString()).Options;
    public DbContextOptions<DriverDbContext> DriverOptions => new DbContextOptionsBuilder<DriverDbContext>()
        .UseNpgsql(_driver.GetConnectionString()).Options;

    public async Task InitializeAsync()
    {
        await _matching.StartAsync();
        await _driver.StartAsync();
        await using var matching = new MatchingDbContext(MatchingOptions);
        await matching.Database.MigrateAsync();
        await using var driver = new DriverDbContext(DriverOptions);
        await driver.Database.MigrateAsync();
    }

    public async Task DisposeAsync()
    {
        await _driver.DisposeAsync();
        await _matching.DisposeAsync();
    }

    internal async Task<ClaimedAttempt[]> SeedAsync(int count = 2)
    {
        var trip = Guid.NewGuid();
        var now = DateTime.UtcNow;
        await using var matching = new MatchingDbContext(MatchingOptions);
        matching.MatchingRounds.Add(MatchingRoundRecord.Create(trip, 7, "v1", now, 1000, count, 60, null, "{}", now));
        await using var driver = new DriverDbContext(DriverOptions);
        var ids = Enumerable.Range(0, count).Select(i => new ClaimedAttempt(trip, 7, i,
            $"reconcile-{trip:N}-{i}", Guid.NewGuid(), 3)).ToArray();
        foreach (var id in ids)
        {
            matching.MatchingAttempts.Add(MatchingAttemptRecord.Create(trip, 7, id.Ordinal, id.DriverId, id.ReservationId, 3, now));
            driver.Drivers.Add(DriverRecord.Available(id.DriverId, 3, now));
        }
        await matching.SaveChangesAsync();
        await driver.SaveChangesAsync();
        return ids;
    }
}
