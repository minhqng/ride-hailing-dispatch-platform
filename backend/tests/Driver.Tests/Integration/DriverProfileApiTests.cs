using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Driver.Infrastructure.Persistence;
using Driver.Tests.Integration;
using Microsoft.EntityFrameworkCore;
using StackExchange.Redis;

namespace Driver.Tests.Integration;

// HTTP proofs for the Trip-only Driver profile read. Only configured columns
// are returned; unknown drivers and empty profiles stay 404 envelopes.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverProfileApiTests : IAsyncLifetime
{
    private const string TripSubject = "driver-profile-test-trip";

    private readonly DriverPostgresFixture _pg;
    private ConnectionMultiplexer _mux = null!;

    public DriverProfileApiTests(DriverPostgresFixture pg) => _pg = pg;

    public async Task InitializeAsync() =>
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

    private async Task SeedProfileAsync(string driverId)
    {
        var options = _pg.PgOptions();
        await DriverSeed.SeedAvailableAsync(options, driverId, 5);
        await using var db = new DriverDbContext(options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE drivers
               SET display_name = {"Minh"},
                   vehicle_model = {"Toyota Vios"},
                   vehicle_color = {"White"},
                   vehicle_plate = {"51A-12345"}
             WHERE driver_id = {driverId}
            """);
    }

    [Fact]
    public async Task TripService_ConfiguredProfile_ReturnsOnlyStoredFields()
    {
        var driverId = $"profile-{Guid.NewGuid():N}";
        await SeedProfileAsync(driverId);

        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/profile");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;
            Assert.Equal(driverId, body.GetProperty("driverId").GetString());
            Assert.Equal("Minh", body.GetProperty("displayName").GetString());
            Assert.Equal("Toyota Vios", body.GetProperty("vehicleModel").GetString());
            Assert.Equal("White", body.GetProperty("vehicleColor").GetString());
            Assert.Equal("51A-12345", body.GetProperty("vehiclePlate").GetString());
            Assert.Equal("AVAILABLE", body.GetProperty("status").GetString());
            Assert.Equal(6, body.EnumerateObject().Count());
        }
    }

    [Fact]
    public async Task TripService_UnconfiguredProfile_ReturnsNulls()
    {
        var driverId = $"profile-empty-{Guid.NewGuid():N}";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), driverId, 1);

        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/profile");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);

            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal(JsonValueKind.Null, body.GetProperty("displayName").ValueKind);
            Assert.Equal(JsonValueKind.Null, body.GetProperty("vehicleModel").ValueKind);
            Assert.Equal(JsonValueKind.Null, body.GetProperty("vehicleColor").ValueKind);
            Assert.Equal(JsonValueKind.Null, body.GetProperty("vehiclePlate").ValueKind);
        }
    }

    [Fact]
    public async Task UnknownDriver_Returns404ProfileUnavailable()
    {
        var driverId = $"profile-unknown-{Guid.NewGuid():N}";
        using var client = Client(TripSubject, "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/profile");
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_PROFILE_UNAVAILABLE", body.GetProperty("code").GetString());
        }
    }

    [Fact]
    public async Task MissingAuthentication_Returns401()
    {
        using var client = Client(null, null, out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/profile");
            Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        }
    }

    [Fact]
    public async Task WrongRole_Returns403()
    {
        using var client = Client(TripSubject, "Driver", out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/profile");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }

    [Fact]
    public async Task WrongServiceSubject_Returns403()
    {
        using var client = Client("not-the-trip-service", "TripService", out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/internal/driver/any-driver/profile");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        }
    }
}
