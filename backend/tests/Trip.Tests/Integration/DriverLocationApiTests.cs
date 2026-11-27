using System.Collections.Concurrent;
using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for the Rider map's current-assignment location.
// Trip ownership and assignment are the only gates; the typed location comes
// from the Driver authority client and never defaults to a coordinate.
[Collection(TripDatabaseCollection.Name)]
public sealed class DriverLocationApiTests : IAsyncLifetime
{
    private static readonly JsonSerializerOptions WebJson = new(JsonSerializerDefaults.Web);

    private readonly TripPostgresFixture _db;

    public DriverLocationApiTests(TripPostgresFixture db) => _db = db;

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    public async Task InitializeAsync()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
    }

    public Task DisposeAsync() => Task.CompletedTask;

    private static string Rider() => "rider-loc-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-loc-" + Guid.NewGuid().ToString("N");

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

    [Fact]
    public async Task OwnedActiveAssignedTrip_ReturnsDriverLocationContract()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, started: true);
        var authority = new ScriptedAuthority().Returns(
            driver, 10.77, 106.70, new DateTime(2026, 11, 27, 8, 6, 0, DateTimeKind.Utc),
            3.25, "ON_TRIP");
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;
            Assert.Equal(driver, body.GetProperty("driverId").GetString());
            Assert.Equal(10.77, body.GetProperty("latitude").GetDouble());
            Assert.Equal(106.70, body.GetProperty("longitude").GetDouble());
            Assert.Equal("ON_TRIP", body.GetProperty("status").GetString());
            Assert.Equal(3.25, body.GetProperty("accuracyMeters").GetDouble());
            Assert.Equal(
                new DateTime(2026, 11, 27, 8, 6, 0, DateTimeKind.Utc),
                body.GetProperty("capturedAt").GetDateTime().ToUniversalTime());
            Assert.Equal(6, body.EnumerateObject().Count());
        }

        Assert.Equal(new[] { driver }, authority.RequestedDriverIds);
    }

    [Fact]
    public async Task ForeignRider_Gets404AndAuthorityIsNotCalled()
    {
        var owner = Rider();
        var attacker = Rider();
        var driver = Driver();
        var trip = await SeedAsync(owner, driver);
        var authority = new ScriptedAuthority().Returns(driver, 10.77, 106.70, DateTime.UtcNow, 5, "DRIVER_ACCEPTED");
        var (factory, client) = Host(_db.ConnectionString, authority, attacker);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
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
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("ACTIVE_TRIP_NOT_FOUND", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task ActiveTripWithoutAssignment_Gets404LocationUnavailable()
    {
        var rider = Rider();
        var trip = await SeedAsync(rider, driver: null);
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task TerminalTrip_Gets404AndDoesNotReadAuthority()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, completed: true);
        var authority = new ScriptedAuthority().Returns(driver, 10.77, 106.70, DateTime.UtcNow, 5, "AVAILABLE");
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Empty(authority.RequestedDriverIds);
    }

    [Fact]
    public async Task AssignedTripWithoutAuthorityLocation_Gets404LocationUnavailable()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver);
        var authority = new ScriptedAuthority();
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
        }

        Assert.Equal(new[] { driver }, authority.RequestedDriverIds);
    }

    [Fact]
    public async Task MalformedAuthorityLocation_FailsClosedWithoutCoordinates()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver);
        var authority = new ScriptedAuthority { Malformed = true };
        var (factory, client) = Host(_db.ConnectionString, authority, rider);
        using (factory)
        using (client)
        {
            var response = await client.GetAsync($"/rides/{trip.TripId}/driver-location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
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
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-location");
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
            var response = await client.GetAsync($"/rides/{Guid.NewGuid()}/driver-location");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }

    private sealed class ScriptedAuthority
    {
        private readonly ConcurrentDictionary<string, LocationPayload> _locations = new();

        public ConcurrentQueue<string> Requested { get; } = new();
        public bool Malformed { get; init; }

        public IReadOnlyList<string> RequestedDriverIds => Requested.ToList();

        public ScriptedAuthority Returns(
            string driverId, double latitude, double longitude,
            DateTime capturedAt, double? accuracyMeters, string status)
        {
            _locations[driverId] = new(driverId, latitude, longitude, capturedAt, accuracyMeters, status);
            return this;
        }

        public HttpResponseMessage Handle(HttpRequestMessage request)
        {
            const string prefix = "/internal/driver/";
            const string suffix = "/location";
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
                        """{"driverId":"someone-else"}""", Encoding.UTF8, "application/json"),
                };
            }

            if (!_locations.TryGetValue(driverId, out var location))
                return new HttpResponseMessage(HttpStatusCode.NotFound);

            return new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent(
                    JsonSerializer.Serialize(location, WebJson), Encoding.UTF8, "application/json"),
            };
        }
    }

    private sealed record LocationPayload(
        string DriverId, double Latitude, double Longitude,
        DateTime CapturedAt, double? AccuracyMeters, string Status);
}
