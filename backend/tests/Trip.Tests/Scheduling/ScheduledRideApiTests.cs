using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Trip.Application.Scheduling;
using Trip.Tests.TestAuth;
using Xunit;

namespace Trip.Tests.Scheduling;

// The real Trip Program entrypoint driven over HTTP without PostgreSQL or
// containers: only the persistence port is replaced, so auth, routing,
// request validation, idempotency and Rider ownership run in production code.
public sealed class ScheduledRideApiFactory : WebApplicationFactory<Program>
{
    public InMemoryScheduledRideStore Store { get; } = new();

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.ConfigureTestServices(services =>
        {
            services.AddAuthentication(options =>
            {
                options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                options.DefaultChallengeScheme = TestAuthHandler.Scheme;
            }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(
                TestAuthHandler.Scheme, _ => { });

            services.RemoveAll<IScheduledRideStore>();
            services.AddSingleton<IScheduledRideStore>(Store);
        });
    }
}

public sealed class ScheduledRideApiTests : IClassFixture<ScheduledRideApiFactory>
{
    private readonly ScheduledRideApiFactory _factory;

    public ScheduledRideApiTests(ScheduledRideApiFactory factory)
    {
        _factory = factory;
    }

    private static string Rider() => "rider-scheduled-" + Guid.NewGuid().ToString("N");

    private static string Key() => "scheduled-key-" + Guid.NewGuid().ToString("N");

    private HttpClient RiderClient(string rider, string? role = "Rider")
    {
        var client = _factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", rider);
        if (role is not null)
        {
            client.DefaultRequestHeaders.Add("X-Test-Role", role);
        }

        return client;
    }

    private static HttpRequestMessage PostScheduled(
        DateTime scheduledAt,
        object? stops = null,
        string? key = null,
        double pickupLat = 10.772,
        double pickupLon = 106.698,
        double dropoffLat = 10.818,
        double dropoffLon = 106.652,
        object? pickup = null,
        string? serviceTier = "CAR")
    {
        var body = new Dictionary<string, object?>
        {
            ["pickup"] = pickup ?? new { latitude = pickupLat, longitude = pickupLon },
            ["dropoff"] = new { latitude = dropoffLat, longitude = dropoffLon },
            ["serviceTier"] = serviceTier,
            ["paymentMethod"] = "CASH",
            ["scheduledAt"] = scheduledAt,
        };
        if (stops is not null)
        {
            body["stops"] = stops;
        }

        var request = new HttpRequestMessage(HttpMethod.Post, "/rides/scheduled")
        {
            Content = JsonContent.Create(body),
        };
        if (key is not null)
        {
            request.Headers.Add("Idempotency-Key", key);
        }

        return request;
    }

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response)
    {
        var text = await response.Content.ReadAsStringAsync();
        return JsonDocument.Parse(text).RootElement;
    }

    private static string Str(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) ? value.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task Create_RequiresAuthenticatedRiderRole()
    {
        using var anon = _factory.CreateClient();
        using var anonResponse = await anon.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(30)));
        Assert.Equal(HttpStatusCode.Unauthorized, anonResponse.StatusCode);

        using var driver = RiderClient(Rider(), "Driver");
        using var driverResponse = await driver.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(30)));
        Assert.Equal(HttpStatusCode.Forbidden, driverResponse.StatusCode);
    }

    [Fact]
    public async Task Create_RequiresPickupAndDropoff()
    {
        using var client = RiderClient(Rider());
        var body = new Dictionary<string, object?>
        {
            ["serviceTier"] = "CAR",
            ["paymentMethod"] = "CASH",
            ["scheduledAt"] = DateTime.UtcNow.AddMinutes(30),
        };
        using var response = await client.PostAsJsonAsync("/rides/scheduled", body);
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task Create_RejectsScheduledAtInsideFiveMinuteLeadTime()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(4)));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Contains("at least 5 minutes", Str(await BodyAsync(response), "message"));
    }

    [Fact]
    public async Task Create_RejectsScheduledAtBeyondTwentyFourHours()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(
            PostScheduled(DateTime.UtcNow.AddHours(24).AddMinutes(5)));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Contains("at most 24 hours", Str(await BodyAsync(response), "message"));
    }

    [Fact]
    public async Task Create_RejectsMoreThanTwoStops()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(PostScheduled(
            DateTime.UtcNow.AddMinutes(30),
            stops: new[]
            {
                new { latitude = 10.78, longitude = 106.69 },
                new { latitude = 10.79, longitude = 106.68 },
                new { latitude = 10.80, longitude = 106.67 },
            }));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Contains("At most 2 stops", Str(await BodyAsync(response), "message"));
    }

    [Fact]
    public async Task Create_RejectsStopAdjacentToPickup()
    {
        using var client = RiderClient(Rider());
        using var response = await client.SendAsync(PostScheduled(
            DateTime.UtcNow.AddMinutes(30),
            stops: new[] { new { latitude = 10.772, longitude = 106.698 } }));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task Create_Returns201Pending_AndIdempotencyKeyReplaysSameRow()
    {
        var rider = Rider();
        var key = Key();
        using var client = RiderClient(rider);

        using var first = await client.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(30), key: key));
        Assert.Equal(HttpStatusCode.Created, first.StatusCode);
        var firstBody = await BodyAsync(first);
        var id = Str(firstBody, "scheduledRideId");
        Assert.False(string.IsNullOrWhiteSpace(id));
        Assert.Equal("PENDING", Str(firstBody, "status"));

        using var replay = await client.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(30), key: key));
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal(id, Str(await BodyAsync(replay), "scheduledRideId"));
        Assert.Single(
            _factory.Store.All(),
            row => row.ScheduledRideId == Guid.Parse(id));
    }

    [Fact]
    public async Task List_ReturnsOnlyLiveRides_NewestFirst_AndCapsAtTwenty()
    {
        var rider = Rider();
        var createdAt = new DateTime(2026, 12, 7, 10, 0, 0, DateTimeKind.Utc);
        var rows = new List<Guid>();
        for (var i = 0; i < 22; i++)
        {
            var row = NewRide(rider, createdAt.AddMinutes(i), ScheduledRideStatus.Pending);
            _factory.Store.Seed(row);
            rows.Add(row.ScheduledRideId);
        }

        _factory.Store.Seed(NewRide(
            rider, createdAt.AddMinutes(30), ScheduledRideStatus.Dispatched));
        _factory.Store.Seed(NewRide(
            rider, createdAt.AddMinutes(31), ScheduledRideStatus.Cancelled));
        _factory.Store.Seed(NewRide(
            rider, createdAt.AddMinutes(32), ScheduledRideStatus.Failed));

        using var client = RiderClient(rider);
        using var response = await client.GetAsync("/rides/scheduled");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);

        var body = await BodyAsync(response);
        var items = body.GetProperty("items").EnumerateArray().ToArray();
        Assert.Equal(20, items.Length);

        // Newest first: the DISPATCHED row is newest live row.
        Assert.Equal("DISPATCHED", Str(items[0], "status"));
        Assert.DoesNotContain(items, item =>
            Str(item, "status") is "CANCELLED" or "FAILED");
        Assert.Equal(ScheduledRideStatus.Dispatched, Str(items[0], "status"));
        Assert.Equal(rows[^1].ToString("D"), Str(items[1], "scheduledRideId"));
    }

    [Fact]
    public async Task Cancel_ForeignRiderGets404_AndOwnerCancelsIdempotently()
    {
        var rider = Rider();
        using var owner = RiderClient(rider);
        using var created = await owner.SendAsync(
            PostScheduled(DateTime.UtcNow.AddMinutes(30)));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var id = Str(await BodyAsync(created), "scheduledRideId");

        using var foreign = RiderClient(Rider());
        using var denied = await foreign.PostAsync($"/rides/scheduled/{id}/cancel", null);
        Assert.Equal(HttpStatusCode.NotFound, denied.StatusCode);

        using var cancelled = await owner.PostAsync($"/rides/scheduled/{id}/cancel", null);
        Assert.Equal(HttpStatusCode.OK, cancelled.StatusCode);
        Assert.Equal("CANCELLED", Str(await BodyAsync(cancelled), "status"));

        using var replay = await owner.PostAsync($"/rides/scheduled/{id}/cancel", null);
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
    }

    [Theory]
    [InlineData(ScheduledRideStatus.Dispatched)]
    [InlineData(ScheduledRideStatus.Failed)]
    public async Task Cancel_DispatchedOrFailed_Returns409(string status)
    {
        var rider = Rider();
        var row = NewRide(rider, DateTime.UtcNow, status);
        _factory.Store.Seed(row);

        using var client = RiderClient(rider);
        using var response = await client.PostAsync(
            $"/rides/scheduled/{row.ScheduledRideId}/cancel", null);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
    }

    private static ScheduledRide NewRide(string rider, DateTime createdAt, string status) => new(
        Guid.NewGuid(),
        rider,
        new Trip.Domain.GeoPoint(10.772, 106.698),
        new Trip.Domain.GeoPoint(10.818, 106.652),
        Array.Empty<Trip.Domain.GeoPoint>(),
        "CAR",
        "CASH",
        PromoCode: null,
        createdAt.AddMinutes(30),
        status,
        TripId: null,
        Attempts: 0,
        LastError: null,
        createdAt,
        createdAt);
}
