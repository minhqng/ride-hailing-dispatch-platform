using System.Net;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Boots the REAL Trip production entrypoint (Program) with the
// Testcontainers connection string injected via standard ASP.NET Core
// test configuration override. No fake startup project.
public sealed class TripPostgresWebFactory : WebApplicationFactory<Program>
{
    // Intentionally minimal: database selection travels via the same
    // ConnectionStrings__TripDatabase environment variable the production
    // compose topology sets, so the test exercises the real binding path.
    // The test method sets and clears it around host boot.
}

[Collection(TripDatabaseCollection.Name)]
public sealed class TripHostTests : IClassFixture<TripPostgresWebFactory>
{
    private static readonly Guid TripId = Guid.Parse("22222222-2222-2222-2222-222222222222");

    private readonly TripPostgresFixture _db;
    private readonly TripPostgresWebFactory _factory;

    public TripHostTests(TripPostgresFixture db, TripPostgresWebFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    [Fact]
    public async Task Host_Boots_WithTestDatabase_HealthOk_And_PersistenceRoundtrips()
    {
        const string variable = "ConnectionStrings__TripDatabase";
        Environment.SetEnvironmentVariable(variable, _db.ConnectionString);
        try
        {
            await BootHealthOkAndRoundtripAsync();
        }
        finally
        {
            Environment.SetEnvironmentVariable(variable, null);
        }
    }

    private async Task BootHealthOkAndRoundtripAsync()
    {
        var client = _factory.CreateClient();

        var health = await client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, health.StatusCode);

        // The DbContext resolved here is the one wired by the production
        // Program from the overridden ConnectionStrings:TripDatabase, proving
        // the host configuration path end to end.
        using var scope = _factory.Services.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<TripDbContext>();

        await db.Database.MigrateAsync();

        var createdAt = new DateTime(2026, 9, 30, 9, 0, 0, DateTimeKind.Utc);
        db.Trips.Add(TripRecord.Create(TripId, "rider-w3-002", "MATCHING", createdAt));
        await db.SaveChangesAsync();
        db.ChangeTracker.Clear();

        var loaded = await db.Trips.SingleAsync(t => t.TripId == TripId);
        Assert.Equal("rider-w3-002", loaded.RiderId);
        Assert.Equal("MATCHING", loaded.State);
    }
}
