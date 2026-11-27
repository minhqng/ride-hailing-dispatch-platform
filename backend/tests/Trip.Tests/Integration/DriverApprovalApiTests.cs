using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Trip.Tests.Integration;

// P0 auth gap: Trip's Driver policy now requires Identity's driverApproved
// claim. Service principals on DriverService remain unaffected.
[Collection(TripDatabaseCollection.Name)]
public sealed class DriverApprovalApiTests
{
    private const string DriverServiceSubject = "driver-approval-test-driver-service";

    private readonly TripPostgresFixture _db;

    public DriverApprovalApiTests(TripPostgresFixture db) => _db = db;

    private HttpClient Client(
        TripApiFactory factory, string connectionString, string subject, string role,
        bool? driverApproved)
    {
        var client = factory.CreateClientWithDatabase(connectionString);
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        client.DefaultRequestHeaders.Add("X-Test-Role", role);
        if (driverApproved is { } approved)
            client.DefaultRequestHeaders.Add("X-Test-Driver-Approved", approved ? "true" : "false");
        return client;
    }

    [Fact]
    public async Task ApprovedDriver_ReadsEarnings()
    {
        using var factory = new TripApiFactory();
        using var client = Client(factory, _db.ConnectionString,
            $"approval-driver-{Guid.NewGuid():N}", "Driver", true);

        using var response = await client.GetAsync("/driver/earnings/summary");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task UnapprovedDriver_IsForbiddenWithDriverNotApproved()
    {
        using var factory = new TripApiFactory();
        using var client = Client(factory, _db.ConnectionString,
            $"approval-pending-{Guid.NewGuid():N}", "Driver", false);

        using var response = await client.GetAsync("/driver/earnings/summary");

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("DRIVER_NOT_APPROVED", body.RootElement.GetProperty("code").GetString());
    }

    [Fact]
    public async Task DriverServiceToken_IsStillAllowedOnInternalRoute()
    {
        using var factory = new TripApiFactory().WithWebHostBuilder(builder =>
        {
            builder.UseSetting("ServiceIdentity:DriverServiceSubject", DriverServiceSubject);
        });
        using var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", DriverServiceSubject);
        client.DefaultRequestHeaders.Add("X-Test-Role", "DriverService");

        using var response = await client.PostAsJsonAsync("/internal/trip/driver-authority", new
        {
            operation = "NotAnOperationalCommand",
            command = new
            {
                operationId = Guid.NewGuid(),
                tripId = Guid.NewGuid(),
                driverId = "driver-1",
                reservationId = Guid.NewGuid(),
                matchingRound = 0,
                expectedVersion = 1,
                correlationId = "approval-test",
            },
        });

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.False(body.RootElement.GetProperty("granted").GetBoolean());
    }
}
