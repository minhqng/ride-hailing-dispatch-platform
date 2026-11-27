using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Driver.Infrastructure.Persistence;
using Driver.Tests.Integration;
using Microsoft.EntityFrameworkCore;
using StackExchange.Redis;

namespace Driver.Tests.Integration;

// HTTP proofs for the Trip-only current-location read. The Driver row is the
// only oracle; the endpoint is read-only and every missing location is a 404
// envelope, never a default coordinate.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverLocationApiTests : IAsyncLifetime
{
    private const string TripSubject = "driver-location-test-trip";
    private static readonly DateTime CapturedAt =
        new(2026, 11, 27, 8, 0, 0, DateTimeKind.Utc);
    private const double Latitude = 10.762622;
    private const double Longitude = 106.660172;
    private const double Accuracy = 4.5;

    private readonly DriverPostgresFixture _pg;
    private ConnectionMultiplexer _mux = null!;

    public DriverLocationApiTests(DriverPostgresFixture pg) => _pg = pg;

    public async Task InitializeAsync() =>
        // Test-only no-server multiplexer: this endpoint never touches Redis.
        _mux = await ConnectionMultiplexer.ConnectAsync(
            "127.0.0.1:1,abortConnect=false,connectTimeout=200,asyncTimeout=200");

    public async Task DisposeAsync() => await _mux.DisposeAsync();

    private HttpClient Client(string? subject, string? role, out DriverApiFactory factory)
    {
        factory = new DriverApiFactory(_mux, _pg.ConnectionString,
            new Dictionary<string, string?>
            {
                ["ServiceIdentity:TripServiceSubject"] = TripSubject,
            });
        var client = factory.CreateClient();
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static async Task SeedLocationAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        DateTime capturedAt,
        double latitude = Latitude,
        double longitude = Longitude,
        double? accuracy = Accuracy)
    {
        await DriverSeed.SeedAvailableAsync(options, driverId, 7);
        await using var db = new DriverDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE drivers
               SET location_lat = {latitude},
                   location_lon = {longitude},
                   location_captured_at = {capturedAt},
                   location_accuracy_meters = {accuracy}
             WHERE driver_id = {driverId}
            """);
    }

    [Fact]
    public async Task MissingAuthentication_Returns401()
    {
        using var client = Client(null, null, out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/location");
            Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        }
    }

    [Fact]
    public async Task WrongRole_Returns403()
    {
        using var client = Client(TripSubject, "Driver", out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/location");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }

    [Fact]
    public async Task WrongServiceSubject_Returns403()
    {
        using var client = Client("not-the-trip-service", "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/location");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }

    [Fact]
    public async Task TripService_ExistingLocation_ReturnsAuthoritativeContract()
    {
        var driverId = $"loc-api-{Guid.NewGuid():N}";
        var options = _pg.PgOptions();
        await SeedLocationAsync(options, driverId, CapturedAt);
        var before = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(before);

        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/location");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;
            Assert.Equal(driverId, body.GetProperty("driverId").GetString());
            Assert.Equal(Latitude, body.GetProperty("latitude").GetDouble());
            Assert.Equal(Longitude, body.GetProperty("longitude").GetDouble());
            Assert.Equal(CapturedAt, body.GetProperty("capturedAt").GetDateTime().ToUniversalTime());
            Assert.Equal(Accuracy, body.GetProperty("accuracyMeters").GetDouble());
            Assert.Equal("AVAILABLE", body.GetProperty("status").GetString());
            Assert.Equal(6, body.EnumerateObject().Count());
        }

        var after = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(after);
        Assert.Equal(before.Version, after.Version);
        Assert.Equal(before.Status, after.Status);
        Assert.Equal(before.UpdatedAt, after.UpdatedAt);
        Assert.Equal(before.LocationLat, after.LocationLat);
        Assert.Equal(before.LocationLon, after.LocationLon);
        Assert.Equal(before.LocationCapturedAt, after.LocationCapturedAt);
    }

    [Fact]
    public async Task UnknownDriver_Returns404LocationUnavailable()
    {
        var driverId = $"loc-unknown-{Guid.NewGuid():N}";
        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
        }
    }

    [Fact]
    public async Task KnownDriverWithoutLocation_Returns404LocationUnavailable()
    {
        var driverId = $"loc-absent-{Guid.NewGuid():N}";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), driverId, 3);

        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/location");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_LOCATION_UNAVAILABLE", body.GetProperty("code").GetString());
        }
    }
}
