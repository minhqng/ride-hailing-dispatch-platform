using System.Net;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Trip.Application;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripHostTests : IClassFixture<TripApiFactory>
{
    private static readonly Guid TripId = Guid.Parse("22222222-2222-2222-2222-222222222222");

    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public TripHostTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    [Fact]
    public async Task Host_Boots_WithTestDatabase_HealthOk_And_PersistenceRoundtrips()
    {
        await BootHealthOkAndRoundtripAsync();
    }

    private async Task BootHealthOkAndRoundtripAsync()
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);

        var health = await client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, health.StatusCode);

        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_db.ConnectionString)
            .Options;
        await using var db = new TripDbContext(options);
        await db.Database.MigrateAsync();

        var createdAt = new DateTime(2026, 9, 30, 9, 0, 0, DateTimeKind.Utc);
        db.Trips.Add(TripRecord.Create(TripId, "rider-host-001", "MATCHING", createdAt));
        await db.SaveChangesAsync();
        db.ChangeTracker.Clear();

        var loaded = await db.Trips.SingleAsync(t => t.TripId == TripId);
        Assert.Equal("rider-host-001", loaded.RiderId);
        Assert.Equal("MATCHING", loaded.State);
    }

    [Fact]
    public async Task Host_ResolvesCommittedRepairWiring_WithSameConfiguredDatabase()
    {
        var host = _factory.CreateHostWithDatabase(_db.ConnectionString);
        using var scope = host.Services.CreateScope();

        var handler = scope.ServiceProvider.GetRequiredService<CreateRideHandler>();
        var reader = scope.ServiceProvider.GetRequiredService<CommittedRideReader>();
        Assert.NotNull(handler);
        Assert.NotNull(reader);

        var probeRider = "rider-di-probe-" + Guid.NewGuid().ToString("N");
        Assert.Null(await reader.FindClaimAsync(probeRider, "key-di-probe"));
        Assert.Null(await reader.GetTripAsync(Guid.NewGuid()));

        using var client = host.CreateClient();
        var health = await client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, health.StatusCode);
    }

    [Fact]
    public async Task TwoHosts_WithPerHostConfig_DoNotShareGlobalState()
    {
        const string variable = "ConnectionStrings__TripDatabase";
        Assert.Null(Environment.GetEnvironmentVariable(variable));

        var clientA = _factory.CreateClientWithDatabase(_db.ConnectionString);
        var clientB = _factory.CreateClientWithDatabase(_db.ConnectionString);

        Assert.Equal(HttpStatusCode.OK, (await clientA.GetAsync("/health/live")).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await clientB.GetAsync("/health/live")).StatusCode);
        Assert.Null(Environment.GetEnvironmentVariable(variable));
    }
}
