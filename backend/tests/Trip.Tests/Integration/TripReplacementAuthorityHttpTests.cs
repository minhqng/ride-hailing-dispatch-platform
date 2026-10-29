extern alias DriverSvc;

using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Trip.Application;
using Trip.Tests.TestAuth;

namespace Trip.Tests.Integration;

// #92: the production Trip -> Driver replacement-evidence path. This exercises
// the REAL Driver entrypoint and the REAL authorization policy (service role +
// configured subject) over the ASP.NET test transport, plus the REAL Trip
// authority endpoint's MatchingService policy. No policy bypass: the test
// bearer scheme only stands in for the external Identity issuer.
[Collection(TripCleanupE2ECollection.Name)]
public sealed class TripReplacementAuthorityHttpTests(TripCleanupE2EFixture e2e)
{
    private const string DriverBaseUrl = "http://driver-replacement-e2e.test/";
    private const string MatchingServiceSubject = "matching-service-e2e";

    private sealed class FixedFactory(HttpClient client) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => client;
    }

    private HttpClient DriverClient(string? bearer = BearerCleanupExecutorOptions.TestTripServiceBearerToken)
    {
        var client = new HttpClient(e2e.DriverHost.Server.CreateHandler())
        {
            BaseAddress = new Uri(DriverBaseUrl),
        };
        if (bearer is not null)
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", bearer);
        return client;
    }

    private HttpDriverReplacementEvidence Evidence(string? bearer = BearerCleanupExecutorOptions.TestTripServiceBearerToken)
    {
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["DriverReplacementEvidence:BaseUrl"] = DriverBaseUrl,
            ["DriverReplacementEvidence:BearerToken"] = bearer ?? "",
        }).Build();
        return new(new FixedFactory(DriverClient(bearer)), config);
    }

    private async Task<(string DriverId, Guid TripId, Guid ReservationId)> ReleasedAsync()
    {
        var driverId = "replacement-evidence-" + Guid.NewGuid().ToString("N")[..8];
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var now = DateTime.UtcNow;
        await using (var db = new DriverDbContext(e2e.DriverDbContextOptions()))
        {
            db.Drivers.Add(DriverRecord.Create(driverId, "RESERVED", 3, reservationId, tripId, now));
            db.ReservationHistory.Add(DriverReservationHistoryRecord.AtReserve(
                reservationId, driverId, tripId, now, 3));
            await db.SaveChangesAsync();
        }

        var released = await new ReleaseDriverService(e2e.DriverDbContextOptions(),
            TimeProvider.System, new DeferredDriverReservationProjection())
            .ReleaseAsync(new(driverId, tripId, reservationId, "rescue"));
        Assert.IsType<ReleaseDriverOutcome.Released>(released);
        return (driverId, tripId, reservationId);
    }

    [Fact]
    public async Task Real_driver_endpoint_returns_exact_historical_release_to_trip_service()
    {
        var (driverId, tripId, reservationId) = await ReleasedAsync();
        await using var db = new DriverDbContext(e2e.DriverDbContextOptions());
        var expected = await db.ReservationHistory.AsNoTracking()
            .SingleAsync(x => x.ReservationId == reservationId);
        Assert.NotNull(expected.ReleasedAt);

        var evidence = await Evidence().QueryAsync(
            new TripReplacementAttempt(tripId, 0, 0, driverId, reservationId, 3), default);
        Assert.Equal("HistoricallyReleased", evidence.Kind);
        Assert.Equal(driverId, evidence.DriverId);
        Assert.Equal(tripId, evidence.TripId);
        Assert.Equal(reservationId, evidence.ReservationId);
        Assert.Equal(DateTime.SpecifyKind(expected.ReleasedAt!.Value, DateTimeKind.Utc),
            evidence.ReleasedAt!.Value.UtcDateTime);

        // Another Driver identity for the same reservation is contradictory,
        // never silently reinterpreted as the released owner.
        var foreign = await Evidence().QueryAsync(
            new TripReplacementAttempt(tripId, 0, 0, "driver-foreign", reservationId, 3), default);
        Assert.NotEqual("HistoricallyReleased", foreign.Kind);
    }

    [Fact]
    public async Task Real_driver_endpoint_fails_closed_without_the_service_credential()
    {
        var (driverId, tripId, reservationId) = await ReleasedAsync();
        var attempt = new TripReplacementAttempt(tripId, 0, 0, driverId, reservationId, 3);

        var anonymous = await Evidence(bearer: null).QueryAsync(attempt, default);
        Assert.Equal("Unavailable", anonymous.Kind);

        var wrong = await Evidence(bearer: "not-the-service-token").QueryAsync(attempt, default);
        Assert.Equal("Unavailable", wrong.Kind);

        using var raw = new HttpClient(e2e.DriverHost.Server.CreateHandler())
        {
            BaseAddress = new Uri(DriverBaseUrl),
        };
        using var unauthorized = await raw.GetAsync(
            $"/internal/driver/reservations/{reservationId:D}?driverId={driverId}&tripId={tripId:D}");
        Assert.Equal(HttpStatusCode.Unauthorized, unauthorized.StatusCode);
    }

    [Fact]
    public async Task Trip_authority_endpoint_requires_the_exact_matching_service_principal()
    {
        using var host = new TripApiFactory().CreateHostWithDatabase(e2e.TripConnectionString);
        using var configured = host.WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("ConnectionStrings:TripDatabase", e2e.TripConnectionString);
            builder.UseSetting("ReplacementTransport:Enabled", "true");
            builder.UseSetting("ServiceIdentity:MatchingServiceSubject", MatchingServiceSubject);
            builder.UseSetting("DriverReplacementEvidence:BaseUrl", DriverBaseUrl);
            builder.UseSetting("DriverReplacementEvidence:BearerToken",
                BearerCleanupExecutorOptions.TestTripServiceBearerToken);
        });
        using var client = configured.CreateClient();

        var request = new
        {
            supersededAttempt = new
            {
                tripId = Guid.NewGuid(), matchingRound = 0, ordinal = 0,
                driverId = "driver-1", reservationId = Guid.NewGuid(), observedDriverVersion = 1
            },
            newMatchingRound = 1,
            sourceOperationId = Guid.NewGuid(),
            tripAuthorityVersion = 1,
        };

        static HttpRequestMessage Message(object body, string sub, string role)
        {
            var message = new HttpRequestMessage(HttpMethod.Post, "/internal/trip/replacement-authority/check")
            {
                Content = JsonContent.Create(body),
            };
            message.Headers.Add("X-Test-Sub", sub);
            message.Headers.Add("X-Test-Role", role);
            return message;
        }

        using (var anonymous = await client.SendAsync(new HttpRequestMessage(
            HttpMethod.Post, "/internal/trip/replacement-authority/check") { Content = JsonContent.Create(request) }))
            Assert.Equal(HttpStatusCode.Unauthorized, anonymous.StatusCode);

        using (var wrongRole = await client.SendAsync(Message(request, MatchingServiceSubject, "TripService")))
            Assert.Equal(HttpStatusCode.Forbidden, wrongRole.StatusCode);

        using (var wrongSubject = await client.SendAsync(Message(request, "another-service", "MatchingService")))
            Assert.Equal(HttpStatusCode.Forbidden, wrongSubject.StatusCode);

        using (var rider = await client.SendAsync(Message(request, "rider-1", "Rider")))
            Assert.Equal(HttpStatusCode.Forbidden, rider.StatusCode);

        using (var driver = await client.SendAsync(Message(request, "driver-1", "Driver")))
            Assert.Equal(HttpStatusCode.Forbidden, driver.StatusCode);

        using var authorized = await client.SendAsync(Message(request, MatchingServiceSubject, "MatchingService"));
        Assert.Equal(HttpStatusCode.OK, authorized.StatusCode);
        var decision = await authorized.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
        Assert.False(decision.GetProperty("permitted").GetBoolean());
        Assert.Equal("replacement-not-admitted", decision.GetProperty("reason").GetString());

        using var malformed = await client.SendAsync(Message(new { }, MatchingServiceSubject, "MatchingService"));
        Assert.Equal(HttpStatusCode.BadRequest, malformed.StatusCode);
    }

    [Fact]
    public void Enabling_replacement_transport_without_required_config_fails_startup()
    {
        using var factory = new TripApiFactory().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("ConnectionStrings:TripDatabase", e2e.TripConnectionString);
            builder.UseSetting("ReplacementTransport:Enabled", "true");
        });

        var error = Assert.Throws<InvalidOperationException>(() => factory.CreateClient());
        Assert.Contains("DriverReplacementEvidence", error.Message);
    }

    [Fact]
    public void Enabling_replacement_transport_with_a_non_https_authority_fails_startup()
    {
        using var factory = new TripApiFactory().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Production");
            builder.UseSetting("ConnectionStrings:TripDatabase", e2e.TripConnectionString);
            builder.UseSetting("ReplacementTransport:Enabled", "true");
            builder.UseSetting("ServiceIdentity:MatchingServiceSubject", MatchingServiceSubject);
            builder.UseSetting("DriverReplacementEvidence:BaseUrl", "http://driver-evidence.test/");
            builder.UseSetting("DriverReplacementEvidence:BearerToken",
                BearerCleanupExecutorOptions.TestTripServiceBearerToken);
        });

        var error = Assert.Throws<InvalidOperationException>(() => factory.CreateClient());
        Assert.Contains("HTTPS", error.Message);
    }

    [Fact]
    public async Task Replacement_authority_endpoint_is_not_mapped_by_default()
    {
        using var host = new TripApiFactory().CreateHostWithDatabase(e2e.TripConnectionString);
        using var client = host.CreateClient();
        using var response = await client.PostAsJsonAsync(
            "/internal/trip/replacement-authority/check", new { });
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }
}
