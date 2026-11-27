using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// API/WAF proofs over the real Program entrypoint + real PostgreSQL:
// valid create, replay, conflicting payload, invalid input, auth/role,
// active conflict, reconciliation lookup (+empty), snapshot shape,
// stable error code + RetryDirective. Test auth travels via test-only
// headers consumed by the test-only scheme; production has no fake auth.
[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public CreateRideApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private static string Rider() => "rider-s2-api-" + Guid.NewGuid().ToString("N");

    private static string Key() => "key-s2-api-" + Guid.NewGuid().ToString("N");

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

    private static HttpRequestMessage PostRide(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon, string key) =>
        new(HttpMethod.Post, "/rides")
        {
            Headers = { { "Idempotency-Key", key } },
            Content = JsonContent.Create(new
            {
                pickup = new { latitude = pickupLat, longitude = pickupLon },
                dropoff = new { latitude = dropoffLat, longitude = dropoffLon },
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
    public async Task Cancel_is_rider_scoped_version_fenced_and_refetchable()
    {
        using var client = RiderClient(Rider());
        using var created = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));
        var id = Str(await BodyAsync(created), "tripId");
        using var foreign = RiderClient(Rider());
        using var denied = await foreign.PostAsJsonAsync($"/rides/{id}/cancel", new { expectedVersion = 1 });
        Assert.Equal(HttpStatusCode.NotFound, denied.StatusCode);
        using var stale = await client.PostAsJsonAsync($"/rides/{id}/cancel", new { expectedVersion = 99 });
        Assert.Equal(HttpStatusCode.Conflict, stale.StatusCode);
        using var cancelled = await client.PostAsJsonAsync($"/rides/{id}/cancel", new { expectedVersion = 1 });
        Assert.Equal(HttpStatusCode.OK, cancelled.StatusCode);
        Assert.Equal("CANCELLED", Str(await BodyAsync(cancelled), "state"));
        using var replay = await client.PostAsJsonAsync($"/rides/{id}/cancel", new { expectedVersion = 1 });
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        using var read = await client.GetAsync($"/rides/{id}");
        Assert.Equal("CANCELLED", Str(await BodyAsync(read), "state"));
    }

    [Fact]
    public async Task ValidCreate_Returns201Snapshot()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, Key()));

        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("MATCHING", Str(body, "state"));
        Assert.True(body.TryGetProperty("tripId", out _));
        Assert.True(body.TryGetProperty("statusVersion", out var v) && v.GetInt64() == 1);
        Assert.True(body.TryGetProperty("fare", out var fare));
        Assert.True(fare.TryGetProperty("priceVersion", out var pv) && pv.GetString() == "p1-v1");
        Assert.True(body.TryGetProperty("pickup", out _));
        Assert.True(body.TryGetProperty("dropoff", out _));
        Assert.True(body.TryGetProperty("matchingRound", out _));
        // W05 assignment reference: present as null when no assignment yet
        // (explicit null, not absent, so clients can distinguish "no assignment"
        // from "contract without assignment").
        Assert.True(body.TryGetProperty("assignedDriverId", out var ad) && ad.ValueKind == System.Text.Json.JsonValueKind.Null);
        Assert.True(body.TryGetProperty("reservationId", out var rs) && rs.ValueKind == System.Text.Json.JsonValueKind.Null);
        Assert.True(body.TryGetProperty("isPaymentAuthorized", out var pa) && pa.GetBoolean() == false);
    }

    [Fact]
    public async Task SameKeyReplay_Returns200SameTrip()
    {
        var rider = Rider();
        var key = Key();
        using var client = RiderClient(rider);

        using var first = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, key));
        Assert.Equal(HttpStatusCode.Created, first.StatusCode);
        var firstId = Str(await BodyAsync(first), "tripId");

        using var second = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, key));
        Assert.Equal(HttpStatusCode.OK, second.StatusCode);
        var secondBody = await BodyAsync(second);
        Assert.Equal(firstId, Str(secondBody, "tripId"));
    }

    [Fact]
    public async Task SameKeyConflictingPayload_Returns409DoNotRetry()
    {
        var rider = Rider();
        var key = Key();
        using var client = RiderClient(rider);

        using var first = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, key));
        Assert.Equal(HttpStatusCode.Created, first.StatusCode);

        using var second = await client.SendAsync(PostRide(10.775, 106.700, 10.820, 106.660, key));
        Assert.Equal(HttpStatusCode.Conflict, second.StatusCode);
        var body = await BodyAsync(second);
        Assert.Equal("IDEMPOTENCY_CONFLICT", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task InvalidCoordinates_Returns400DoNotRetry()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(PostRide(91.0, 0.0, 10.0, 0.0, Key()));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task MissingIdempotencyKey_Returns400()
    {
        using var client = RiderClient(Rider());
        var request = new HttpRequestMessage(HttpMethod.Post, "/rides")
        {
            Content = JsonContent.Create(new
            {
                pickup = new { latitude = 10.772, longitude = 106.698 },
                dropoff = new { latitude = 10.818, longitude = 106.652 },
            }),
        };
        using var response = await client.SendAsync(request);

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task Unauthenticated_Returns401Reauth()
    {
        using var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        using var response = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("UNAUTHENTICATED", Str(body, "code"));
        Assert.Equal("REAUTH_OR_USER_ACTION", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task WrongRole_Returns403Reauth()
    {
        using var client = RiderClient(Rider(), role: "Driver");
        using var response = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("FORBIDDEN", Str(body, "code"));
        Assert.Equal("REAUTH_OR_USER_ACTION", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task BodyRiderId_IsNeverTrusted()
    {
        // Even if a client sends a foreign riderId in body/query, the Trip is
        // owned by the authenticated subject. The contract carries no riderId
        // field at all; this test pins that the created Trip belongs to the
        // auth subject using a body with an extra ignored field.
        var rider = Rider();
        using var client = RiderClient(rider);
        var request = new HttpRequestMessage(HttpMethod.Post, "/rides")
        {
            Headers = { { "Idempotency-Key", Key() } },
            Content = JsonContent.Create(new
            {
                riderId = "someone-else",
                pickup = new { latitude = 10.772, longitude = 106.698 },
                dropoff = new { latitude = 10.818, longitude = 106.652 },
            }),
        };
        using var response = await client.SendAsync(request);
        Assert.Equal(HttpStatusCode.Created, response.StatusCode);

        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;
        await using var db = new TripDbContext(options);
        var tripId = Guid.Parse(Str(await BodyAsync(response), "tripId"));
        var record = await db.Trips.SingleAsync(r => r.TripId == tripId);
        Assert.Equal(rider, record.RiderId);
    }

    [Fact]
    public async Task SecondActiveCreate_Returns409RefreshResource()
    {
        var rider = Rider();
        using var client = RiderClient(rider);

        using var first = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));
        Assert.Equal(HttpStatusCode.Created, first.StatusCode);
        var firstId = Str(await BodyAsync(first), "tripId");

        using var second = await client.SendAsync(PostRide(10.780, 106.700, 10.820, 106.660, Key()));
        Assert.Equal(HttpStatusCode.Conflict, second.StatusCode);
        var body = await BodyAsync(second);
        Assert.Equal("ACTIVE_TRIP_CONFLICT", Str(body, "code"));
        Assert.Equal("REFRESH_RESOURCE", Str(body, "retryDirective"));
        Assert.Equal(firstId, Str(body, "resourceId"));
    }

    [Fact]
    public async Task GetActive_ReturnsCanonicalSnapshot()
    {
        var rider = Rider();
        using var client = RiderClient(rider);

        using var created = await client.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));
        var createdId = Str(await BodyAsync(created), "tripId");

        using var response = await client.GetAsync("/rides/active");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal(createdId, Str(body, "tripId"));
        Assert.Equal("MATCHING", Str(body, "state"));
    }

    [Fact]
    public async Task GetActive_WhenNone_Returns404()
    {
        using var client = RiderClient(Rider());
        using var response = await client.GetAsync("/rides/active");

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task GetActive_IsScopedToAuthenticatedRider()
    {
        var riderA = Rider();
        var riderB = Rider();
        using var clientA = RiderClient(riderA);
        using var clientB = RiderClient(riderB);

        using var created = await clientA.SendAsync(PostRide(10.772, 106.698, 10.818, 106.652, Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);

        // Rider B has no Trip: B must see 404, never A's Trip.
        using var responseB = await clientB.GetAsync("/rides/active");
        Assert.Equal(HttpStatusCode.NotFound, responseB.StatusCode);
    }

    [Fact]
    public async Task ErrorEnvelope_NeverLeaksInternals()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(PostRide(91.0, 0.0, 10.0, 0.0, Key()));
        var text = await response.Content.ReadAsStringAsync();

        Assert.DoesNotContain("ux_trips_rider_one_active", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("ride_create_keys", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("Npgsql", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("stack", text, StringComparison.OrdinalIgnoreCase);
    }
}
