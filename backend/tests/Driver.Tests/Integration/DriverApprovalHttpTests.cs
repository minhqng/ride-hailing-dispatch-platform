using System.Net;
using System.Text.Json;
using Driver.Tests.Integration;
using StackExchange.Redis;

namespace Driver.Tests.Integration;

// P0 auth gap: Identity's driverApproved claim must gate the Driver host's
// "Driver" policy, while configured service principals remain unaffected.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverApprovalHttpTests : IAsyncLifetime
{
    private const string TripSubject = "driver-approval-test-trip";

    private readonly DriverPostgresFixture _pg;
    private ConnectionMultiplexer _mux = null!;

    public DriverApprovalHttpTests(DriverPostgresFixture pg) => _pg = pg;

    public async Task InitializeAsync() =>
        // Test-only no-server multiplexer: these routes never touch Redis.
        _mux = await ConnectionMultiplexer.ConnectAsync(
            "127.0.0.1:1,abortConnect=false,connectTimeout=200,asyncTimeout=200");

    public Task DisposeAsync() => _mux.DisposeAsync().AsTask();

    private HttpClient Client(
        string subject, string role, bool? driverApproved, out DriverApiFactory factory)
    {
        factory = new DriverApiFactory(_mux, _pg.ConnectionString,
            new Dictionary<string, string?>
            {
                ["ServiceIdentity:TripServiceSubject"] = TripSubject,
            });
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        client.DefaultRequestHeaders.Add("X-Test-Role", role);
        if (driverApproved is { } approved)
            client.DefaultRequestHeaders.Add("X-Test-Driver-Approved", approved ? "true" : "false");
        return client;
    }

    [Fact]
    public async Task ApprovedDriver_ReadsState()
    {
        var driverId = $"approval-ok-{Guid.NewGuid():N}";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), driverId, 4);

        using var client = Client(driverId, "Driver", true, out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/driver/state");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            Assert.Equal(driverId, body.RootElement.GetProperty("driverId").GetString());
            Assert.Equal("AVAILABLE", body.RootElement.GetProperty("status").GetString());
        }
    }

    [Fact]
    public async Task UnapprovedDriver_IsForbiddenWithDriverNotApproved()
    {
        var driverId = $"approval-pending-{Guid.NewGuid():N}";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), driverId, 4);

        using var client = Client(driverId, "Driver", false, out var factory);
        using (factory)
        {
            var response = await client.GetAsync("/driver/state");
            Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
            using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            Assert.Equal("DRIVER_NOT_APPROVED", body.RootElement.GetProperty("code").GetString());
        }
    }

    [Fact]
    public async Task ConfiguredTripService_IsStillAllowed()
    {
        var driverId = $"approval-service-{Guid.NewGuid():N}";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), driverId, 2);

        using var client = Client(TripSubject, "TripService", null, out var factory);
        using (factory)
        {
            var response = await client.GetAsync($"/internal/driver/{driverId}/assignment");
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            Assert.Equal(driverId, body.RootElement.GetProperty("driverId").GetString());
        }
    }
}
