using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// PostgreSQL proofs for membership calculation/persistence and the membership
// discount flowing through CreateRide -> receipt.
[Collection(TripDatabaseCollection.Name)]
public sealed class MembershipDbTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public MembershipDbTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    private static string Rider() => "rider-membership-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-membership-" + Guid.NewGuid().ToString("N");
    private static string Key() => "key-membership-" + Guid.NewGuid().ToString("N");

    private HttpClient Client(string subject)
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        return client;
    }

    private async Task<global::Trip.Domain.Trip> SeedCompletedAsync(
        string rider, string driver, DateTime at,
        string tier = TripServiceTier.Motorbike,
        MembershipBenefit? membership = null,
        string paymentMethod = TripPaymentMethod.Card)
    {
        var pickup = PricingTestData.Pickup;
        var dropoff = PricingTestData.Dropoff;
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, pickup, dropoff,
            PricingTestData.Fare(tier, at, membership), at, tier, paymentMethod);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driver, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, at.AddMinutes(2)));
        Assert.True(trip.MarkPaymentAuthorized(driver, reservation, 0, "auth-" + trip.TripId, at.AddMinutes(3)));
        Assert.True(trip.StartTrip(driver, reservation, 0, at.AddMinutes(4)));
        Assert.True(trip.CompleteTrip(driver, reservation, 0, at.AddMinutes(5)));

        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    private async Task<MembershipSnapshot> RecomputeAsync(string rider, DateTime now)
    {
        await using var db = new TripDbContext(Options);
        var service = new MembershipService(db, new MembershipOptions());
        return await service.GetAsync(rider, now);
    }

    private async Task EnsureMigratedAsync()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
    }

    [Fact]
    public async Task FiveCompletedPaidTrips_BecomeSilver_Idempotently()
    {
        // Authorized CARD trips qualify under the membership compatibility rule.
        await EnsureMigratedAsync();
        var rider = Rider();
        var now = DateTime.UtcNow;
        for (var i = 0; i < 5; i++)
            await SeedCompletedAsync(rider, Driver(), now.AddHours(-10 + i));

        var first = await RecomputeAsync(rider, now);
        var second = await RecomputeAsync(rider, now);

        Assert.Equal(MembershipTier.Silver, first.Benefit.Tier);
        Assert.Equal(5, first.Stats.CompletedTrips);
        Assert.Equal(MembershipTier.Silver, second.Benefit.Tier);
        Assert.Equal("GOLD", second.NextTier);

        await using var db = new TripDbContext(Options);
        Assert.Equal(1, await db.Memberships.CountAsync(x => x.RiderId == rider));
        var row = await db.Memberships.AsNoTracking().SingleAsync(x => x.RiderId == rider);
        Assert.Equal(MembershipTier.Silver, row.Tier);
        Assert.False(row.IsOverride);
    }

    [Fact]
    public async Task UnconfirmedCashTrips_NeverQualifyAsPaid_Membership()
    {
        // Simulator authorization cannot make an unconfirmed CASH trip count as paid spend.
        await EnsureMigratedAsync();
        var rider = Rider();
        var now = DateTime.UtcNow;
        for (var i = 0; i < 5; i++)
            await SeedCompletedAsync(rider, Driver(), now.AddHours(-10 + i),
                paymentMethod: TripPaymentMethod.Cash);

        var snapshot = await RecomputeAsync(rider, now);

        // MembershipStats.CompletedTrips counts only PAID trips in the window
        // (spend.Count — pre-existing semantics), so five unconfirmed-CASH
        // completed trips contribute nothing: no tier progress, no spend.
        Assert.Equal(0, snapshot.Stats.CompletedTrips);
        Assert.Equal(MembershipTier.Bronze, snapshot.Benefit.Tier);
        Assert.Equal(0, snapshot.Stats.SpendMinor);
    }

    [Fact]
    public async Task CreateRide_ExposesDemoGoldDiscount()
    {
        const string rider = "rider-demo";
        using var client = Client(rider);

        using var created = await client.SendAsync(new HttpRequestMessage(HttpMethod.Post, "/rides")
        {
            Headers = { { "Idempotency-Key", Key() } },
            Content = JsonContent.Create(new
            {
                pickup = new { latitude = 10.772, longitude = 106.698 },
                dropoff = new { latitude = 10.818, longitude = 106.652 },
                serviceTier = TripServiceTier.Car,
                paymentMethod = TripPaymentMethod.Card,
            }),
        });

        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var createdBody = JsonDocument.Parse(await created.Content.ReadAsStringAsync()).RootElement;
        var createPricing = createdBody.GetProperty("pricing");
        Assert.Equal("GOLD", createPricing.GetProperty("membershipTier").GetString());
        Assert.Equal(6_558, createPricing.GetProperty("membershipDiscountMinor").GetInt64());
        Assert.Equal(124_595, createPricing.GetProperty("totalMinor").GetInt64());
    }

    [Fact]
    public async Task Receipt_ExposesMembershipBreakdown()
    {
        await EnsureMigratedAsync();
        var rider = Rider();
        var driver = Driver();
        var gold = new MembershipBenefit(MembershipTier.Gold, 500, 50_000);
        var trip = await SeedCompletedAsync(
            rider, driver, DateTime.UtcNow.AddHours(-2), TripServiceTier.Car, gold);

        using var client = Client(rider);
        using var receipt = await client.GetAsync($"/rides/{trip.TripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, receipt.StatusCode);
        var fare = JsonDocument.Parse(await receipt.Content.ReadAsStringAsync())
            .RootElement.GetProperty("fare");
        Assert.Equal(124_595, fare.GetProperty("fareMinor").GetInt64());
        Assert.Equal("GOLD", fare.GetProperty("pricing").GetProperty("membershipTier").GetString());
        Assert.Equal(6_558, fare.GetProperty("pricing").GetProperty("membershipDiscountMinor").GetInt64());
    }
}
