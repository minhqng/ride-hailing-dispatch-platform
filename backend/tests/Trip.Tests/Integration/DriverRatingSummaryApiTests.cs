using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for the Driver income rating chip. Ratings are
// Trip-owned rows; the aggregate is scoped to the authenticated Driver and
// only completed, rated Trips contribute. Test auth is the existing test-only
// header scheme.
[Collection(TripDatabaseCollection.Name)]
public sealed class DriverRatingSummaryApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public DriverRatingSummaryApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    private static string Rider() => "rider-rating-chip-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-rating-chip-" + Guid.NewGuid().ToString("N");

    private HttpClient Client(string subject, string? role = "Driver")
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private async Task<global::Trip.Domain.Trip> SeedCompletedAsync(
        string rider, string driver, DateTime at, int? stars = null)
    {
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            PricingTestData.Fare(TripServiceTier.Motorbike, at), at);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driver, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, at.AddMinutes(2)));
        Assert.True(trip.RecordDriverArrived(driver, reservation, 0, at.AddMinutes(3)));
        Assert.True(trip.MarkPaymentAuthorized(
            driver, reservation, 0, "auth-" + trip.TripId, at.AddMinutes(4)));
        Assert.True(trip.StartTrip(driver, reservation, 0, at.AddMinutes(5)));
        Assert.True(trip.CompleteTrip(driver, reservation, 0, at.AddMinutes(6)));

        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        if (stars is { } value)
        {
            db.Ratings.Add(TripRating.Create(
                trip.TripId, rider, driver, value, 0, at.AddMinutes(7)));
            await db.SaveChangesAsync();
        }

        return trip;
    }

    // A rating row cannot be written through the API for a cancelled Trip, so
    // seed the stale row directly to prove the aggregate itself excludes it.
    private async Task SeedCancelledRatingAsync(string rider, string driver, int stars)
    {
        var at = DateTime.UtcNow.AddHours(-3);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            PricingTestData.Fare(TripServiceTier.Motorbike, at), at);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driver, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, at.AddMinutes(2)));
        trip.CancelBeforeStart(at.AddMinutes(3));

        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        db.Ratings.Add(TripRating.Create(
            trip.TripId, rider, driver, stars, 0, at.AddMinutes(4)));
        await db.SaveChangesAsync();
    }

    [Fact]
    public async Task NoRatings_ReturnsNullAverageAndZeroCount()
    {
        var driver = Driver();
        await SeedCompletedAsync(Rider(), driver, DateTime.UtcNow.AddHours(-2));
        using var client = Client(driver);

        using var response = await client.GetAsync("/driver/rating-summary");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(JsonValueKind.Null, body.GetProperty("average").ValueKind);
        Assert.Equal(0, body.GetProperty("count").GetInt32());
        Assert.Equal(2, body.EnumerateObject().Count());
    }

    [Fact]
    public async Task KnownRatings_ReturnsExactAverageAndCount()
    {
        var driver = Driver();
        var now = DateTime.UtcNow;
        await SeedCompletedAsync(Rider(), driver, now.AddHours(-3), stars: 5);
        await SeedCompletedAsync(Rider(), driver, now.AddHours(-2), stars: 4);
        using var client = Client(driver);

        using var response = await client.GetAsync("/driver/rating-summary");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(4.5, body.GetProperty("average").GetDouble());
        Assert.Equal(2, body.GetProperty("count").GetInt32());
    }

    [Fact]
    public async Task DriverIsolation_AndCancelledTrips_AreExcluded()
    {
        var driverA = Driver();
        var driverB = Driver();
        var now = DateTime.UtcNow;
        await SeedCompletedAsync(Rider(), driverA, now.AddHours(-3), stars: 3);
        await SeedCancelledRatingAsync(Rider(), driverA, stars: 1);
        await SeedCompletedAsync(Rider(), driverB, now.AddHours(-2), stars: 5);
        await SeedCompletedAsync(Rider(), driverB, now.AddHours(-1), stars: 5);

        using var clientA = Client(driverA);
        using var summaryA = await clientA.GetAsync("/driver/rating-summary");
        Assert.Equal(HttpStatusCode.OK, summaryA.StatusCode);
        var bodyA = await summaryA.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(3, bodyA.GetProperty("average").GetDouble());
        Assert.Equal(1, bodyA.GetProperty("count").GetInt32());

        using var clientB = Client(driverB);
        using var summaryB = await clientB.GetAsync("/driver/rating-summary");
        Assert.Equal(HttpStatusCode.OK, summaryB.StatusCode);
        var bodyB = await summaryB.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(5, bodyB.GetProperty("average").GetDouble());
        Assert.Equal(2, bodyB.GetProperty("count").GetInt32());
    }
}
