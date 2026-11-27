using System.Collections.Concurrent;
using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for the Rider active-trip Driver profile. Trip
// ownership and assignment are the only gates; profile fields come from the
// scripted Driver authority and ratings only from Trip-owned rows.
[Collection(TripDatabaseCollection.Name)]
public sealed class DriverProfileApiTests : IAsyncLifetime
{
    private static readonly JsonSerializerOptions WebJson = new(JsonSerializerDefaults.Web);

    private readonly TripPostgresFixture _db;

    public DriverProfileApiTests(TripPostgresFixture db) => _db = db;

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    public async Task InitializeAsync()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
    }

    public Task DisposeAsync() => Task.CompletedTask;

    private static string Rider() => "rider-profile-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-profile-" + Guid.NewGuid().ToString("N");

    private static (DriverLocationApiFactory Factory, HttpClient Client) Host(
        string connectionString,
        ScriptedAuthority authority,
        string? subject,
        string? role = "Rider")
    {
        var factory = new DriverLocationApiFactory(connectionString, authority.Handle);
        var client = factory.CreateClient();
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return (factory, client);
    }

    private async Task<global::Trip.Domain.Trip> SeedAsync(
        string rider,
        string? driver,
        bool started = false,
        bool completed = false)
    {
        var now = PricingTestData.At;
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            PricingTestData.Fare(), now);

        if (driver is not null)
        {
            var reservation = Guid.NewGuid();
            Assert.True(trip.RecordDriverReservation(driver, reservation, 0, now.AddMinutes(1)));
            Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, now.AddMinutes(2)));
            if (started || completed)
            {
                Assert.True(trip.MarkPaymentAuthorized(
                    driver, reservation, 0, "auth-" + trip.TripId, now.AddMinutes(3)));
                Assert.True(trip.StartTrip(driver, reservation, 0, now.AddMinutes(4)));
            }

            if (completed)
                Assert.True(trip.CompleteTrip(driver, reservation, 0, now.AddMinutes(5)));
        }

        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    private async Task AddRatingAsync(Guid tripId, string rider, string driver, int stars)
    {
        await using var db = new TripDbContext(Options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO trip_ratings ("TripId", "RiderId", "DriverId", "Stars", "TipMinor", "CreatedAt")
            VALUES ({tripId}, {rider}, {driver}, {stars}, 0, {DateTime.UtcNow})
            """);
    }

    [Fact]
    public async Task OwnedActiveAssignedTrip_ReturnsProfileAndRatingAggregation()
    {
        var rider = Rider();
        var driver = Driver();

        var first = await SeedAsync(Rider(), driver, completed: true);
        var second = await SeedAsync(Rider(), driver, completed: true);
        await AddRatingAsync(first.TripId, first.RiderId, driver, 4);
        await AddRatingAsync(second.TripId, second.RiderId, driver, 5);

        var active = await SeedAsync(rider, driver, started: true);
        var authority = new ScriptedAuthority().Returns(
            driver, "Minh", "Toyota Vios", "White", "51A-12345", "ON_TRIP");
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{active.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;
            Assert.Equal(driver, body.GetProperty("driverId").GetString());
            Assert.Equal("Minh", body.GetProperty("displayName").GetString());
            Assert.Equal("Toyota Vios", body.GetProperty("vehicleModel").GetString());
            Assert.Equal("White", body.GetProperty("vehicleColor").GetString());
            Assert.Equal("51A-12345", body.GetProperty("vehiclePlate").GetString());
            Assert.Equal(4.5, body.GetProperty("ratingAverage").GetDouble());
            Assert.Equal(2, body.GetProperty("ratingCount").GetInt32());
            Assert.Equal(7, body.EnumerateObject().Count());
        }

        Assert.Equal(new[] { driver }, authority.RequestedDriverIds);
    }

    [Fact]
    public async Task NoRatings_ReturnsNullAverageAndZeroCount()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, started: true);
        var authority = new ScriptedAuthority().Returns(
            driver, null, null, null, null, "ON_TRIP");
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal(JsonValueKind.Null, body.GetProperty("displayName").ValueKind);
            Assert.Equal(JsonValueKind.Null, body.GetProperty("ratingAverage").ValueKind);
            Assert.Equal(0, body.GetProperty("ratingCount").GetInt32());
        }
    }

    [Fact]
    public async Task ForeignRider_Gets404AndAuthorityIsNotCalled()
    {
        var owner = Rider();
        var attacker = Rider();
        var driver = Driver();
        var trip = await SeedAsync(owner, driver);
        var authority = new ScriptedAuthority().Returns(
            driver, "Minh", "Toyota Vios", "White", "51A-12345", "RESERVED");
        var (factory, client) = Host(_db.ConnectionString, authority, attacker);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var text = await response.Content.ReadAsStringAsync();
            var body = JsonDocument.Parse(text).RootElement;
            Assert.Equal("ACTIVE_TRIP_NOT_FOUND", body.GetProperty("code").GetString());
            Assert.DoesNotContain(driver, text);
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task UnknownTrip_Gets404AndAuthorityIsNotCalled()
    {
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, Rider());
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("ACTIVE_TRIP_NOT_FOUND", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task TerminalTrip_Gets404UnavailableAndDoesNotReadAuthority()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, completed: true);
        var authority = new ScriptedAuthority().Returns(
            driver, "Minh", "Toyota Vios", "White", "51A-12345", "AVAILABLE");
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_PROFILE_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task ActiveTripWithoutAssignment_Gets404Unavailable()
    {
        var rider = Rider();
        var trip = await SeedAsync(rider, driver: null);
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_PROFILE_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task AuthorityWithoutProfile_Gets404Unavailable()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver);
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_PROFILE_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Equal(new[] { driver }, authority.RequestedDriverIds);
    }

    [Fact]
    public async Task MalformedAuthorityProfile_FailsClosed()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver);
        var authority = new ScriptedAuthority { Malformed = true };
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_PROFILE_UNAVAILABLE", body.GetProperty("code").GetString());
        }
    }

    [Fact]
    public async Task MissingAuthentication_Returns401()
    {
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, subject: null, role: null);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-profile");
            Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        }
    }

    [Fact]
    public async Task WrongRole_Returns403()
    {
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, Rider(), role: "Driver");
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-profile");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }

    private sealed class ScriptedAuthority
    {
        private readonly ConcurrentDictionary<string, ProfilePayload> _profiles = new();

        public ConcurrentQueue<string> Requested { get; } = new();
        public bool Malformed { get; init; }

        public IReadOnlyList<string> RequestedDriverIds => Requested.ToList();

        public ScriptedAuthority Returns(
            string driverId, string? displayName, string? vehicleModel,
            string? vehicleColor, string? vehiclePlate, string status)
        {
            _profiles[driverId] = new(
                driverId, displayName, vehicleModel, vehicleColor, vehiclePlate, status);
            return this;
        }

        public HttpResponseMessage Handle(HttpRequestMessage request)
        {
            const string prefix = "/internal/driver/";
            const string suffix = "/profile";
            var path = request.RequestUri?.AbsolutePath ?? string.Empty;
            if (!path.StartsWith(prefix, StringComparison.Ordinal) ||
                !path.EndsWith(suffix, StringComparison.Ordinal))
                return new HttpResponseMessage(HttpStatusCode.BadRequest);

            var driverId = Uri.UnescapeDataString(path[prefix.Length..^suffix.Length]);
            Requested.Enqueue(driverId);

            if (Malformed)
            {
                return new HttpResponseMessage(HttpStatusCode.OK)
                {
                    Content = new StringContent(
                        """{"driverId":"someone-else","status":"AVAILABLE"}""",
                        Encoding.UTF8, "application/json"),
                };
            }

            if (!_profiles.TryGetValue(driverId, out var profile))
                return new HttpResponseMessage(HttpStatusCode.NotFound);

            return new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent(
                    JsonSerializer.Serialize(profile, WebJson), Encoding.UTF8, "application/json"),
            };
        }
    }

    private sealed record ProfilePayload(
        string DriverId, string? DisplayName, string? VehicleModel,
        string? VehicleColor, string? VehiclePlate, string Status);
}
