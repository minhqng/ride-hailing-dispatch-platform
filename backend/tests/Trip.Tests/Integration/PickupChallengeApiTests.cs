extern alias DriverSvc;

using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json;
using DriverDb = DriverSvc::Driver.Infrastructure.Persistence.DriverDbContext;
using DriverApp = DriverSvc::Driver.Application;
using DriverPersistence = DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using Trip.Api;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Black-box W12 PickupChallenge lifecycle over the real Kestrel Trip host,
// production JWT validator, real Driver assignment authority host and
// disposable PostgreSQL schemas. Challenge rows are seeded through the
// production factory with the host's registered protector; every observable
// change below travels through the authenticated public endpoints.
[Collection(TripDatabaseCollection.Name)]
public sealed class PickupChallengeApiTests(TripPostgresFixture postgres) : IAsyncLifetime
{
    private readonly string key = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    private const string Session = "pickup-api-test-session";
    private WebApplicationFactory<Program> tripHost = null!;
    private WebApplicationFactory<DriverSvc::Program> driverHost = null!;
    private HttpClient driver = null!;
    private string tripConnection = "";
    private DbContextOptions<TripDbContext> TripOptions => new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(tripConnection).Options;
    private DbContextOptions<DriverDb> driverOptions = null!;
    private string driverConnection = "";
    private Dictionary<string, string?> settings = null!;

    private Dictionary<string, string?> Config() => new()
    {
        ["Authentication:Issuer"] = "pickup-api-test-issuer",
        ["Authentication:Audience"] = "pickup-api-test-api",
        ["Authentication:SigningKey"] = key,
        ["ServiceIdentity:TripServiceSubject"] = "pickup-api-test-trip",
        ["ServiceIdentity:DriverServiceSubject"] = "pickup-api-test-driver",
        ["ServiceIdentity:MatchingServiceSubject"] = "pickup-api-test-matching",
        ["DriverAuthority:BearerToken"] = Token("pickup-api-test-trip", "TripService"),
        ["TripAuthority:BearerToken"] = Token("pickup-api-test-driver", "DriverService"),
        // The rescue command is mapped only with the replacement transport
        // (DEC-W11-REPLACEMENT-TRANSPORT §6), so this host runs the rescue
        // deployment mode.
        ["ReplacementTransport:Enabled"] = "true",
        ["DriverReplacementEvidence:BaseUrl"] = "http://driver:8080",
        ["DriverReplacementEvidence:BearerToken"] = Token("pickup-api-test-trip", "TripService")
    };

    private string Token(string subject, string role = "Driver", long epoch = 1)
    {
        var claims = new List<System.Security.Claims.Claim>
        {
            new("sub", subject), new("role", role),
            new("driver_session_epoch", epoch.ToString()), new("driver_session_id", Session)
        };
        if (role == "Driver")
        {
            // Production Identity always emits driverApproved; Trip's Driver
            // policy fails closed without it (RideAuthResultHandler).
            claims.Add(new System.Security.Claims.Claim("driverApproved", "true"));
        }
        return new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken("pickup-api-test-issuer", "pickup-api-test-api",
            claims, expires: DateTime.UtcNow.AddMinutes(10), signingCredentials: new SigningCredentials(
                new SymmetricSecurityKey(System.Text.Encoding.UTF8.GetBytes(key)), SecurityAlgorithms.HmacSha256)));
    }

    public async Task InitializeAsync()
    {
        tripConnection = await CreateSchemaConnectionAsync("pickup_trip_");
        await using (var db = new TripDbContext(TripOptions)) await db.Database.MigrateAsync();
        driverConnection = await CreateSchemaConnectionAsync("pickup_driver_");
        driverOptions = new DbContextOptionsBuilder<DriverDb>().UseNpgsql(driverConnection).Options;
        await using (var db = new DriverDb(driverOptions)) await db.Database.MigrateAsync();
        settings = Config();
        settings["ConnectionStrings:TripDatabase"] = tripConnection;
        settings["ConnectionStrings:DriverDatabase"] = driverConnection;
        driverHost = CreateDriverHost();
        driverHost.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        driver = driverHost.CreateClient();
        settings["DriverAuthority:BaseUrl"] = driver.BaseAddress!.ToString();
        tripHost = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(s => s.AddDbContext<TripDbContext>(o => o.UseNpgsql(tripConnection)));
        });
        tripHost.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        using var probe = tripHost.CreateClient();
        driverHost.Services.GetRequiredService<IConfiguration>()["TripAuthority:BaseUrl"] = probe.BaseAddress!.ToString();
    }

    private async Task<string> CreateSchemaConnectionAsync(string prefix)
    {
        var schema = prefix + Guid.NewGuid().ToString("N");
        await using var connection = new NpgsqlConnection(postgres.ConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand("CREATE SCHEMA " + schema, connection);
        await command.ExecuteNonQueryAsync();
        return new NpgsqlConnectionStringBuilder(postgres.ConnectionString) { SearchPath = schema }.ConnectionString;
    }

    private WebApplicationFactory<DriverSvc::Program> CreateDriverHost() =>
        new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(s =>
            {
                s.AddDbContext<DriverDb>(o => o.UseNpgsql(driverConnection));
                s.AddSingleton<TimeProvider>(TimeProvider.System);
                s.AddSingleton<DriverApp.IDriverReservationProjection, UnexercisedProjection>();
                s.AddScoped<DriverApp.AcceptDriverTripService>();
                s.AddScoped<DriverApp.ReleaseDriverService>();
                s.AddScoped<DriverApp.MarkTripStartedService>();
                s.AddScoped<DriverApp.MarkTripCompletedService>();
                s.AddSingleton<DriverApp.ITripLifecycleAuthority, DriverApp.HttpTripLifecycleAuthority>();
            });
        });

    public async Task DisposeAsync()
    {
        driver.Dispose();
        await tripHost.DisposeAsync();
        await driverHost.DisposeAsync();
        // The collection owns the disposable PostgreSQL container, including schemas.
    }

    private sealed class UnexercisedProjection : DriverApp.IDriverReservationProjection
    {
        public Task<DriverApp.ReservationProjectionOutcome> RefreshAsync(string id,
            DriverSvc::Driver.Domain.DriverStatus status, int version, CancellationToken ct) =>
            Task.FromResult(new DriverApp.ReservationProjectionOutcome(
                DriverApp.ReservationProjectionResult.Degraded, "redis-not-exercised-by-this-test"));
    }

    private sealed record Seed(Trip.Domain.Trip Trip, Guid Reservation, Guid ChallengeId,
        string DriverId, string RiderId);

    // Mirrors DriverRuntimeHttpTests.SeedAsync(ready: true), additionally
    // creating the W12 challenge atomically with the assignment through the
    // production factory and the host's registered Data Protection protector.
    private async Task<Seed> SeedAsync()
    {
        var now = DateTime.UtcNow;
        var driverId = "pickup-driver-" + Guid.NewGuid().ToString("N");
        var riderId = "pickup-rider-" + Guid.NewGuid().ToString("N");
        var resource = Trip.Domain.Trip.Create(Guid.NewGuid(), riderId, new GeoPoint(10, 106),
            new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
        var reservation = Guid.NewGuid();
        await using (var db = new DriverDb(driverOptions))
        {
            db.Drivers.Add(DriverPersistence.DriverRecord.Available(driverId, 0, now));
            await db.SaveChangesAsync();
            await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE drivers SET session_epoch = 1, lifecycle_session_id = {Session}, lifecycle_sequence_no = -1, lifecycle_message_id = {Guid.NewGuid().ToString()}, lifecycle_captured_at = {now}, lifecycle_command = 'SESSION_RECOVERY' WHERE driver_id = {driverId}");
        }
        var reserve = new DriverApp.ReserveDriverService(driverOptions, TimeProvider.System, new UnexercisedProjection());
        var reserved = await reserve.ReserveAsync(new(driverId, resource.TripId, reservation, 0, new(0, resource.TripId.ToString(), null)));
        Assert.IsType<DriverApp.ReserveDriverOutcome.Reserved>(reserved);

        resource.RecordDriverReservation(driverId, reservation, 0, now);
        resource.RecordDriverAccepted(driverId, reservation, 0, now);
        resource.MarkPaymentAuthorized(driverId, reservation, 0, "fixture-authorized-" + resource.TripId, now);
        var challenge = PickupChallengeFactory.Create(resource, now,
            tripHost.Services.GetRequiredService<PickupPinProtector>());
        resource.AttachPickupChallenge(challenge.ChallengeId);
        await using (var db = new TripDbContext(TripOptions))
        {
            db.PickupChallenges.Add(challenge);
            await new TripRepository(db).AddAsync(resource);
        }
        return new(resource, reservation, challenge.ChallengeId, driverId, riderId);
    }

    private HttpClient Client(string subject, string role = "Driver")
    {
        var client = tripHost.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token(subject, role));
        return client;
    }

    private static async Task<JsonElement> JsonAsync(HttpResponseMessage response)
    {
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        return document.RootElement.Clone();
    }

    private static async Task<string> PinAsync(HttpClient rider, Guid tripId)
    {
        using var response = await rider.GetAsync($"rides/{tripId}/pickup-challenge");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var pin = (await JsonAsync(response)).GetProperty("pin").GetString();
        Assert.NotNull(pin);
        return pin!;
    }

    private static Task<HttpResponseMessage> VerifyAsync(HttpClient driver, Guid tripId, Guid challengeId, string pin) =>
        driver.PostAsJsonAsync($"driver/rides/{tripId}/pickup/verify", new { challengeId, pin });

    [Fact]
    public async Task Rider_reads_current_pin_while_normal_snapshot_never_exposes_it()
    {
        var seed = await SeedAsync();
        using var rider = Client(seed.RiderId, "Rider");

        using var challenge = await rider.GetAsync($"rides/{seed.Trip.TripId}/pickup-challenge");
        Assert.Equal(HttpStatusCode.OK, challenge.StatusCode);
        var body = await JsonAsync(challenge);
        Assert.Equal(seed.ChallengeId, body.GetProperty("challengeId").GetGuid());
        var pin = body.GetProperty("pin").GetString();
        Assert.NotNull(pin);
        Assert.Matches("^[0-9]{6}$", pin);
        Assert.Equal("ACTIVE", body.GetProperty("state").GetString());
        Assert.True(body.GetProperty("expiresAt").GetDateTimeOffset() > DateTimeOffset.UtcNow);

        using var snapshotResponse = await rider.GetAsync($"rides/{seed.Trip.TripId}");
        Assert.Equal(HttpStatusCode.OK, snapshotResponse.StatusCode);
        var snapshotText = await snapshotResponse.Content.ReadAsStringAsync();
        using var snapshot = JsonDocument.Parse(snapshotText);
        Assert.Equal("ACTIVE", snapshot.RootElement.GetProperty("pickupVerificationState").GetString());
        Assert.False(snapshot.RootElement.TryGetProperty("pin", out _));
        Assert.DoesNotContain("\"pin\"", snapshotText, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task Another_rider_gets_not_found_for_the_pickup_challenge()
    {
        var seed = await SeedAsync();
        using var foreign = Client("pickup-rider-foreign-" + Guid.NewGuid().ToString("N"), "Rider");

        using var challenge = await foreign.GetAsync($"rides/{seed.Trip.TripId}/pickup-challenge");
        Assert.Equal(HttpStatusCode.NotFound, challenge.StatusCode);
        Assert.Equal("PICKUP_CHALLENGE_NOT_FOUND", (await JsonAsync(challenge)).GetProperty("code").GetString());

        using var ride = await foreign.GetAsync($"rides/{seed.Trip.TripId}");
        Assert.Equal(HttpStatusCode.NotFound, ride.StatusCode);
    }

    [Fact]
    public async Task Wrong_pin_is_rejected_correct_pin_verifies_and_duplicate_verify_replays()
    {
        var seed = await SeedAsync();
        using var rider = Client(seed.RiderId, "Rider");
        var pin = await PinAsync(rider, seed.Trip.TripId);
        using var driver = Client(seed.DriverId);
        var wrong = pin == "000000" ? "000001" : "000000";

        using var rejected = await VerifyAsync(driver, seed.Trip.TripId, seed.ChallengeId, wrong);
        Assert.Equal(HttpStatusCode.BadRequest, rejected.StatusCode);
        Assert.Equal("PICKUP_PIN_INVALID", (await JsonAsync(rejected)).GetProperty("code").GetString());

        using var verified = await VerifyAsync(driver, seed.Trip.TripId, seed.ChallengeId, pin);
        Assert.Equal(HttpStatusCode.OK, verified.StatusCode);
        var verifiedBody = await JsonAsync(verified);
        Assert.True(verifiedBody.GetProperty("verified").GetBoolean());
        Assert.Equal(seed.ChallengeId, verifiedBody.GetProperty("challengeId").GetGuid());
        Assert.Equal("VERIFIED", verifiedBody.GetProperty("state").GetString());

        using var replay = await VerifyAsync(driver, seed.Trip.TripId, seed.ChallengeId, pin);
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.True((await JsonAsync(replay)).GetProperty("verified").GetBoolean());
    }

    [Fact]
    public async Task Start_is_precondition_failed_before_verify_and_succeeds_after_verify()
    {
        var seed = await SeedAsync();
        using var rider = Client(seed.RiderId, "Rider");
        var pin = await PinAsync(rider, seed.Trip.TripId);
        using var driver = Client(seed.DriverId);
        var body = new
        {
            operationId = Guid.NewGuid(),
            reservationId = seed.Reservation,
            matchingRound = 0,
            expectedVersion = seed.Trip.Version
        };
        var route = $"driver/rides/{seed.Trip.TripId}/start";

        using var blocked = await driver.PostAsJsonAsync(route, body);
        Assert.Equal(HttpStatusCode.PreconditionFailed, blocked.StatusCode);
        Assert.Equal("PICKUP_VERIFICATION_REQUIRED",
            (await JsonAsync(blocked)).GetProperty("code").GetString());

        using var verified = await VerifyAsync(driver, seed.Trip.TripId, seed.ChallengeId, pin);
        Assert.Equal(HttpStatusCode.OK, verified.StatusCode);

        using var started = await driver.PostAsJsonAsync(route, body);
        Assert.Equal(HttpStatusCode.OK, started.StatusCode);
        Assert.Equal("IN_PROGRESS", (await JsonAsync(started)).GetProperty("state").GetString());
    }

    [Fact]
    public async Task Revocation_rejects_pin_read_and_start_and_rescue_revokes_the_current_row()
    {
        // Rescue clears the current pointer, so the Rider endpoint reports the
        // Trip as no longer pickup-active; the durable row must be REVOKED.
        var rescued = await SeedAsync();
        using (var driver = Client(rescued.DriverId))
        using (var response = await driver.PostAsJsonAsync($"rides/{rescued.Trip.TripId}/unable-to-pickup",
            new { expectedVersion = rescued.Trip.Version, reservationId = rescued.Reservation, matchingRound = 0 }))
        {
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        }
        long rescuedVersion;
        await using (var db = new TripDbContext(TripOptions))
        {
            Assert.Equal(TripPickupChallenge.Revoked,
                (await db.PickupChallenges.AsNoTracking().SingleAsync(x => x.ChallengeId == rescued.ChallengeId)).State);
            var row = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == rescued.Trip.TripId);
            Assert.Null(row.CurrentPickupChallengeId);
            rescuedVersion = row.Version;
        }
        using (var rider = Client(rescued.RiderId, "Rider"))
        using (var read = await rider.GetAsync($"rides/{rescued.Trip.TripId}/pickup-challenge"))
        {
            Assert.Equal(HttpStatusCode.Conflict, read.StatusCode);
            Assert.Equal("PICKUP_CHALLENGE_INACTIVE", (await JsonAsync(read)).GetProperty("code").GetString());
        }
        using (var driver = Client(rescued.DriverId))
        using (var blocked = await driver.PostAsJsonAsync($"driver/rides/{rescued.Trip.TripId}/start",
            new { operationId = Guid.NewGuid(), reservationId = rescued.Reservation, matchingRound = 0, expectedVersion = rescuedVersion }))
        {
            Assert.Equal(HttpStatusCode.Conflict, blocked.StatusCode);
        }

        // The revoked-current branch itself: a REVOKED row still bound to the
        // Trip must surface 410 on read/verify and 412 at the Start guard.
        var revoked = await SeedAsync();
        await using (var db = new TripDbContext(TripOptions))
        {
            var now = DateTime.SpecifyKind(DateTime.UtcNow, DateTimeKind.Utc);
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trip_pickup_challenges SET state = 'REVOKED', revoked_at = {now}, updated_at = {now} WHERE challenge_id = {revoked.ChallengeId}");
        }
        using (var rider = Client(revoked.RiderId, "Rider"))
        using (var read = await rider.GetAsync($"rides/{revoked.Trip.TripId}/pickup-challenge"))
        {
            Assert.Equal(HttpStatusCode.Gone, read.StatusCode);
            Assert.Equal("PICKUP_CHALLENGE_REVOKED", (await JsonAsync(read)).GetProperty("code").GetString());
        }
        using (var driver = Client(revoked.DriverId))
        {
            using var verify = await VerifyAsync(driver, revoked.Trip.TripId, revoked.ChallengeId, "000000");
            Assert.Equal(HttpStatusCode.Gone, verify.StatusCode);
            Assert.Equal("PICKUP_CHALLENGE_REVOKED", (await JsonAsync(verify)).GetProperty("code").GetString());

            using var blocked = await driver.PostAsJsonAsync($"driver/rides/{revoked.Trip.TripId}/start",
                new { operationId = Guid.NewGuid(), reservationId = revoked.Reservation, matchingRound = 0, expectedVersion = revoked.Trip.Version });
            Assert.Equal(HttpStatusCode.PreconditionFailed, blocked.StatusCode);
            Assert.Equal("PICKUP_VERIFICATION_REQUIRED", (await JsonAsync(blocked)).GetProperty("code").GetString());
        }
    }

    [Fact]
    public async Task Expired_challenge_cannot_be_read_verified_or_started()
    {
        var seed = await SeedAsync();
        using var rider = Client(seed.RiderId, "Rider");
        var pin = await PinAsync(rider, seed.Trip.TripId);
        await using (var db = new TripDbContext(TripOptions))
        {
            var expired = DateTime.SpecifyKind(DateTime.UtcNow.AddMinutes(-5), DateTimeKind.Utc);
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trip_pickup_challenges SET expires_at = {expired} WHERE challenge_id = {seed.ChallengeId}");
        }

        using var read = await rider.GetAsync($"rides/{seed.Trip.TripId}/pickup-challenge");
        Assert.Equal(HttpStatusCode.Gone, read.StatusCode);
        Assert.Equal("PICKUP_CHALLENGE_EXPIRED", (await JsonAsync(read)).GetProperty("code").GetString());

        using var driver = Client(seed.DriverId);
        using var verify = await VerifyAsync(driver, seed.Trip.TripId, seed.ChallengeId, pin);
        Assert.Equal(HttpStatusCode.Gone, verify.StatusCode);
        Assert.Equal("PICKUP_CHALLENGE_EXPIRED", (await JsonAsync(verify)).GetProperty("code").GetString());

        using var blocked = await driver.PostAsJsonAsync($"driver/rides/{seed.Trip.TripId}/start",
            new { operationId = Guid.NewGuid(), reservationId = seed.Reservation, matchingRound = 0, expectedVersion = seed.Trip.Version });
        Assert.Equal(HttpStatusCode.PreconditionFailed, blocked.StatusCode);
        Assert.Equal("PICKUP_VERIFICATION_REQUIRED", (await JsonAsync(blocked)).GetProperty("code").GetString());
    }
}
