using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.Extensions.DependencyInjection;
using Trip.Application;
using Xunit;

namespace Trip.Tests.Integration;

// W05 REST/system skeleton proofs over the real Trip host + real PostgreSQL:
// standalone boot, CreateRide correctness, snapshot readback with assignment
// reference, auth scoping, and stable error semantics. Domain progression
// itself is proven in TripLifecycleTests + TripLifecyclePersistenceTests;
// this suite proves the HTTP contract that B/C/Android consume.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripLifecycleApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public TripLifecycleApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private static string Rider() => "rider-w5-api-" + Guid.NewGuid().ToString("N");

    private static string Key() => "key-w5-api-" + Guid.NewGuid().ToString("N");

    private HttpClient RiderClient(string rider, string? role = "Rider")
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        client.DefaultRequestHeaders.Add("X-Test-Sub", rider);
        if (role is not null)
        {
            client.DefaultRequestHeaders.Add("X-Test-Role", role);
        }

        return client;
    }

    private static HttpRequestMessage PostRide(string key) =>
        new(HttpMethod.Post, "/rides")
        {
            Headers = { { "Idempotency-Key", key } },
            Content = JsonContent.Create(new
            {
                pickup = new { latitude = 10.772, longitude = 106.698 },
                dropoff = new { latitude = 10.818, longitude = 106.652 },
            }),
        };

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response)
    {
        var text = await response.Content.ReadAsStringAsync();
        return JsonDocument.Parse(text).RootElement;
    }

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task StandaloneBoot_HealthLive_Ready_Info_Green()
    {
        using var client = RiderClient(Rider());
        using var live = await client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, live.StatusCode);
        using var ready = await client.GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.OK, ready.StatusCode);
        using var info = await client.GetAsync("/info");
        Assert.Equal(HttpStatusCode.OK, info.StatusCode);
    }

    [Fact]
    public async Task CreateRide_ThenGetById_ReturnsCanonicalSnapshotWithAssignmentReference()
    {
        var rider = Rider();
        using var client = RiderClient(rider);

        using var created = await client.SendAsync(PostRide(Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var createdBody = await BodyAsync(created);
        var tripId = Str(createdBody, "tripId");
        Assert.NotEqual(string.Empty, tripId);

        // New Trip has no assignment yet: explicit nulls + unauthorized payment.
        Assert.Equal("MATCHING", Str(createdBody, "state"));
        Assert.True(createdBody.TryGetProperty("assignedDriverId", out var ad) &&
            ad.ValueKind == JsonValueKind.Null);
        Assert.True(createdBody.TryGetProperty("reservationId", out var rs) &&
            rs.ValueKind == JsonValueKind.Null);
        Assert.True(createdBody.TryGetProperty("isPaymentAuthorized", out var pa) &&
            pa.GetBoolean() == false);

        using var fetched = await client.GetAsync($"/rides/{tripId}");
        Assert.Equal(HttpStatusCode.OK, fetched.StatusCode);
        var fetchedBody = await BodyAsync(fetched);
        Assert.Equal(tripId, Str(fetchedBody, "tripId"));
        Assert.Equal("MATCHING", Str(fetchedBody, "state"));
        Assert.True(fetchedBody.TryGetProperty("matchingRound", out _));
        Assert.True(fetchedBody.TryGetProperty("statusVersion", out _));
    }

    [Fact]
    public async Task GetById_ReturnsPersistedCurrentAssignmentForRiderSnapshot()
    {
        var rider = Rider();
        var reservationId = Guid.NewGuid();
        var now = new DateTime(2026, 10, 15, 8, 0, 0, DateTimeKind.Utc);
        using var host = _factory.CreateHostWithDatabase(_db.ConnectionString);
        using var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", rider);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        using var created = await client.SendAsync(PostRide(Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = Guid.Parse(Str(await BodyAsync(created), "tripId"));
        using (var scope = host.Services.CreateScope())
        {
            var handler = scope.ServiceProvider.GetRequiredService<RecordDriverReservationHandler>();
            var recorded = await handler.HandleAsync(
                new(tripId, "driver-a-w06", reservationId, 0, 1), now);
            Assert.Equal(RecordDriverReservationStatus.Applied, recorded.Status);
        }
        using var response = await client.GetAsync($"/rides/{tripId}");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal(tripId.ToString(), Str(body, "tripId"));
        Assert.Equal("DRIVER_RESERVED", Str(body, "state"));
        Assert.Equal("driver-a-w06", Str(body, "assignedDriverId"));
        Assert.Equal(reservationId.ToString(), Str(body, "reservationId"));
        Assert.Equal(0, body.GetProperty("matchingRound").GetInt32());
        Assert.Equal(2, body.GetProperty("statusVersion").GetInt32());
    }

    [Fact]
    public async Task GetById_IsScopedToAuthenticatedRider()
    {
        var riderA = Rider();
        var riderB = Rider();
        using var clientA = RiderClient(riderA);
        using var clientB = RiderClient(riderB);

        using var created = await clientA.SendAsync(PostRide(Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = Str(await BodyAsync(created), "tripId");

        // Foreign Rider sees 404, never the Trip.
        using var foreign = await clientB.GetAsync($"/rides/{tripId}");
        Assert.Equal(HttpStatusCode.NotFound, foreign.StatusCode);
    }

    [Fact]
    public async Task GetById_UnknownId_Returns404WithoutLeak()
    {
        using var client = RiderClient(Rider());
        using var response = await client.GetAsync($"/rides/{Guid.NewGuid()}");
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        var text = await response.Content.ReadAsStringAsync();
        Assert.DoesNotContain("Npgsql", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("trips", text, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task GetById_Unauthenticated_Returns401()
    {
        using var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        using var response = await client.GetAsync($"/rides/{Guid.NewGuid()}");
        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }
}
