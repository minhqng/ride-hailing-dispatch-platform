using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using RideHailing.Messaging;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

// W11 Driver-facing Ride Rescue HTTP contract on the real Trip host + PostgreSQL:
// actor identity comes from auth, the exact current Driver may report an
// inability to pick up, and the canonical snapshot immediately exposes the same
// Trip in RECOVERING with its superseded assignment retained until cleanup.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripRescueApiTests : IClassFixture<TripApiFactory>
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public TripRescueApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private static string Rider() => "rider-w11-api-" + Guid.NewGuid().ToString("N");

    private static string Key() => "key-w11-api-" + Guid.NewGuid().ToString("N");

    private static HttpClient Client(WebApplicationFactory<Program> host, string? subject, string? role)
    {
        var client = host.CreateClient();
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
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

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response) =>
        JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;

    private static MessageEnvelopeV1<JsonElement> DriverMessage(string type,
        Guid tripId, int round, string driverId, Guid reservationId, long version) => new(
        Guid.NewGuid(), type, 1, DateTimeOffset.UtcNow, "w11-api", "w11-api", driverId, version,
        JsonSerializer.SerializeToElement(
            // The delivered W10 acceptance contract requires the business
            // OperationId on DriverAccepted facts.
            new TripIntegrationFact(tripId, round, driverId, reservationId,
                OperationId: type == "DriverAccepted" ? Guid.NewGuid() : null), Web));

    private async Task<(Guid TripId, long Version, string DriverId, Guid ReservationId)> AcceptedTripAsync(
        WebApplicationFactory<Program> host)
    {
        using var rider = Client(host, Rider(), "Rider");
        using var created = await rider.SendAsync(PostRide(Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = Guid.Parse((await BodyAsync(created)).GetProperty("tripId").GetString()!);

        var driverId = "driver-rescue-api-" + Guid.NewGuid().ToString("N")[..8];
        var reservationId = Guid.NewGuid();
        using var scope = host.Services.CreateScope();
        var handler = scope.ServiceProvider.GetRequiredService<TripMessageHandler>();
        await handler.HandleAsync(DriverMessage("DriverReserved",
            tripId, 0, driverId, reservationId, 1), default);
        await handler.HandleAsync(DriverMessage("DriverAccepted",
            tripId, 0, driverId, reservationId, 2), default);

        // MATCHING(1) -> DRIVER_RESERVED(2) -> DRIVER_ACCEPTED(3).
        return (tripId, 3, driverId, reservationId);
    }

    [Fact]
    public async Task Current_driver_rescue_is_idempotent_and_returns_canonical_recovering_snapshot()
    {
        using var host = _factory.CreateRescueHost(_db.ConnectionString);
        var (tripId, _, driverId, reservationId) = await AcceptedTripAsync(host);
        using var driver = Client(host, driverId, "Driver");

        using var first = await driver.SendAsync(new HttpRequestMessage(HttpMethod.Post,
            $"/rides/{tripId}/unable-to-pickup")
        {
            Content = JsonContent.Create(new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            })
        });
        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        var body = await BodyAsync(first);
        Assert.Equal("RECOVERING", body.GetProperty("state").GetString());
        Assert.Equal(tripId.ToString(), body.GetProperty("tripId").GetString());
        Assert.Equal(0, body.GetProperty("matchingRound").GetInt32());
        Assert.Equal(driverId, body.GetProperty("assignedDriverId").GetString());
        Assert.Equal(reservationId.ToString(), body.GetProperty("reservationId").GetString());

        // Lost-response replay: same exact Driver/assignment is a safe no-op,
        // not a second rescue cycle.
        using var replay = await driver.SendAsync(new HttpRequestMessage(HttpMethod.Post,
            $"/rides/{tripId}/unable-to-pickup")
        {
            Content = JsonContent.Create(new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            })
        });
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal("RECOVERING", (await BodyAsync(replay)).GetProperty("state").GetString());
    }

    [Fact]
    public async Task Stale_expected_reservation_or_round_is_rejected_without_mutation()
    {
        using var host = _factory.CreateRescueHost(_db.ConnectionString);
        var (tripId, _, driverId, reservationId) = await AcceptedTripAsync(host);
        using var driver = Client(host, driverId, "Driver");

        using var wrongReservation = await driver.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup",
            new { expectedVersion = 3L, reservationId = Guid.NewGuid(), matchingRound = 0 });
        Assert.Equal(HttpStatusCode.Conflict, wrongReservation.StatusCode);

        using var wrongRound = await driver.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup",
            new { expectedVersion = 3L, reservationId, matchingRound = 1 });
        Assert.Equal(HttpStatusCode.Conflict, wrongRound.StatusCode);

        // Neither stale command mutated the Trip; the exact current assignment
        // (including the original expectedVersion) is still the only one that
        // may rescue it.
        using var exact = await driver.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup",
            new { expectedVersion = 3L, reservationId, matchingRound = 0 });
        Assert.Equal(HttpStatusCode.OK, exact.StatusCode);
    }

    [Fact]
    public async Task Rescue_requires_driver_role_and_exact_current_assignment()
    {
        using var host = _factory.CreateRescueHost(_db.ConnectionString);
        var (tripId, _, driverId, reservationId) = await AcceptedTripAsync(host);

        using var anonymous = Client(host, null, null);
        using var unauthorized = await anonymous.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup", new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            });
        Assert.Equal(HttpStatusCode.Unauthorized, unauthorized.StatusCode);

        using var rider = Client(host, Rider(), "Rider");
        using var forbidden = await rider.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup", new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            });
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);

        using var foreign = Client(host, "driver-rescue-foreign", "Driver");
        using var rejected = await foreign.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup", new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            });
        Assert.Equal(HttpStatusCode.Conflict, rejected.StatusCode);

        using var owner = Client(host, driverId, "Driver");
        // None of the rejected attempts mutated the Trip: the original version
        // and assignment still authorize the exact command.
        using var applied = await owner.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup", new
            {
                expectedVersion = 3L,
                reservationId,
                matchingRound = 0
            });
        Assert.Equal(HttpStatusCode.OK, applied.StatusCode);
    }

    [Fact]
    public async Task Rescue_command_is_not_mapped_without_the_replacement_transport_and_mutates_nothing()
    {
        // DEC-W11-REPLACEMENT-TRANSPORT §6 (default deny on both sides): the
        // rescue command may only be reachable where a replacement consumer can
        // open the next matching round. Unmapped means the request never reaches
        // the handler, so the Trip cannot enter RECOVERING.
        using var host = _factory.CreateHostWithDatabase(_db.ConnectionString);
        // Control: the same host serves the ordinary Trip surface, so the 404
        // below is the gate and not a missing route table.
        using var probe = Client(host, null, null);
        Assert.Equal(HttpStatusCode.OK, (await probe.GetAsync("/health/live")).StatusCode);

        var riderId = Rider();
        using var rider = Client(host, riderId, "Rider");
        using var created = await rider.SendAsync(PostRide(Key()));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = Guid.Parse((await BodyAsync(created)).GetProperty("tripId").GetString()!);
        var driverId = "driver-rescue-gate-" + Guid.NewGuid().ToString("N")[..8];
        var reservationId = Guid.NewGuid();
        using (var scope = host.Services.CreateScope())
        {
            var handler = scope.ServiceProvider.GetRequiredService<TripMessageHandler>();
            await handler.HandleAsync(DriverMessage("DriverReserved",
                tripId, 0, driverId, reservationId, 1), default);
            await handler.HandleAsync(DriverMessage("DriverAccepted",
                tripId, 0, driverId, reservationId, 2), default);
        }

        using var driver = Client(host, driverId, "Driver");
        using var response = await driver.PostAsJsonAsync(
            $"/rides/{tripId}/unable-to-pickup",
            new { expectedVersion = 3L, reservationId, matchingRound = 0 });
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);

        // The Trip is still the same live pre-start assignment at its original
        // version: no RECOVERING, no rescueCount, no assignment change.
        using var snapshot = await rider.GetAsync($"/rides/{tripId}");
        Assert.Equal(HttpStatusCode.OK, snapshot.StatusCode);
        var body = await BodyAsync(snapshot);
        Assert.Equal("DRIVER_ACCEPTED", body.GetProperty("state").GetString());
        Assert.Equal(3, body.GetProperty("statusVersion").GetInt64());
        Assert.Equal(0, body.GetProperty("matchingRound").GetInt32());
        Assert.Equal(driverId, body.GetProperty("assignedDriverId").GetString());
        Assert.Equal(reservationId.ToString(), body.GetProperty("reservationId").GetString());
    }
}
