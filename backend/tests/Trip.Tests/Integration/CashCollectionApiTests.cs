extern alias DriverSvc;

using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text.Json;
using DriverApp = DriverSvc::Driver.Application;
using DriverDb = DriverSvc::Driver.Infrastructure.Persistence.DriverDbContext;
using DriverPersistence = DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using Trip.Api;
using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Exercise Trip and Driver assignment authority over Kestrel with real PostgreSQL.
[Collection(TripDatabaseCollection.Name)]
public sealed class CashCollectionApiTests(TripPostgresFixture postgres) : IAsyncLifetime
{
    private readonly string key = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    private const string Session = "cash-api-test-session";
    private WebApplicationFactory<Program> tripHost = null!;
    private WebApplicationFactory<DriverSvc::Program> driverHost = null!;
    private HttpClient driverAuthorityProbe = null!;
    private string tripConnection = "";
    private DbContextOptions<TripDbContext> TripOptions => new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(tripConnection).Options;
    private DbContextOptions<DriverDb> driverOptions = null!;
    private Dictionary<string, string?> settings = null!;
    // R1-O3/R1-O4 fault injectors: disarmed unless a test arms them.
    private readonly PlantRivalMembershipInterceptor rivalMembership = new();
    private readonly FailMembershipSaveInterceptor failingMembership = new();

    private Dictionary<string, string?> Config() => new()
    {
        ["Authentication:Issuer"] = "cash-api-test-issuer",
        ["Authentication:Audience"] = "cash-api-test-api",
        ["Authentication:SigningKey"] = key,
        ["ServiceIdentity:TripServiceSubject"] = "cash-api-test-trip",
        ["ServiceIdentity:DriverServiceSubject"] = "cash-api-test-driver",
        ["DriverAuthority:BearerToken"] = Token("cash-api-test-trip", "TripService"),
        ["TripAuthority:BearerToken"] = Token("cash-api-test-driver", "DriverService")
    };

    private string Token(string subject, string role = "Driver", long epoch = 1)
    {
        var claims = new List<Claim>
        {
            new("sub", subject), new("role", role),
            new("driver_session_epoch", epoch.ToString()), new("driver_session_id", Session)
        };
        if (role == "Driver")
        {
            // Production Identity always emits driverApproved; Trip's Driver
            // policy fails closed without it (RideAuthResultHandler).
            claims.Add(new Claim("driverApproved", "true"));
        }
        return new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken("cash-api-test-issuer", "cash-api-test-api",
            claims, expires: DateTime.UtcNow.AddMinutes(10), signingCredentials: new SigningCredentials(
                new SymmetricSecurityKey(System.Text.Encoding.UTF8.GetBytes(key)), SecurityAlgorithms.HmacSha256)));
    }

    public async Task InitializeAsync()
    {
        tripConnection = await CreateSchemaConnectionAsync("cash_trip_");
        await using (var db = new TripDbContext(TripOptions)) await db.Database.MigrateAsync();
        var driverConnection = await CreateSchemaConnectionAsync("cash_driver_");
        driverOptions = new DbContextOptionsBuilder<DriverDb>().UseNpgsql(driverConnection).Options;
        await using (var db = new DriverDb(driverOptions)) await db.Database.MigrateAsync();
        settings = Config();
        settings["ConnectionStrings:TripDatabase"] = tripConnection;
        settings["ConnectionStrings:DriverDatabase"] = driverConnection;
        driverHost = CreateDriverHost();
        driverHost.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        driverAuthorityProbe = driverHost.CreateClient();
        settings["DriverAuthority:BaseUrl"] = driverAuthorityProbe.BaseAddress!.ToString();
        StartTripHost();
    }

    private void StartTripHost()
    {
        tripHost = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(s => s.AddDbContext<TripDbContext>(
                o => o.UseNpgsql(tripConnection).AddInterceptors(rivalMembership, failingMembership)));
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
                s.AddDbContext<DriverDb>(o => o.UseNpgsql(settings["ConnectionStrings:DriverDatabase"]!));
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
        driverAuthorityProbe.Dispose();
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

    // Registers a Driver row whose current device session matches the token
    // claims the test host mints. The cash-collection fence is the session
    // epoch/id plus the durable Trip row itself: after completion the
    // Driver authority no longer carries the reservation, exactly as in
    // production.
    private async Task RegisterDriverAsync(string driverId)
    {
        var now = DateTime.UtcNow;
        await using (var db = new DriverDb(driverOptions))
        {
            db.Drivers.Add(DriverPersistence.DriverRecord.Available(driverId, 0, now));
            await db.SaveChangesAsync();
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE drivers SET session_epoch = 1, lifecycle_session_id = {Session}, lifecycle_sequence_no = -1, lifecycle_message_id = {Guid.NewGuid().ToString()}, lifecycle_captured_at = {now}, lifecycle_command = 'SESSION_RECOVERY' WHERE driver_id = {driverId}");
        }
    }

    private sealed record CompletedSeed(Trip.Domain.Trip Trip, Guid Reservation, string DriverId, string RiderId, long FareMinor);

    // Drives the real aggregate through the public lifecycle to a COMPLETED
    // CASH (or CARD) trip with the frozen p1-v1 CAR golden fare (131,153) and
    // persists it through the production repository. No saga rows are seeded
    // unless a test explicitly adds one: the CASH money truth must derive
    // solely from the attestation fact, never from the simulator saga.
    private async Task<CompletedSeed> SeedCompletedAsync(
        string paymentMethod = TripPaymentMethod.Cash,
        string? driverId = null,
        long? tipMinor = null,
        DateTime? completedAt = null)
    {
        driverId ??= "cash-driver-" + Guid.NewGuid().ToString("N");
        await RegisterDriverAsync(driverId);
        var riderId = "cash-rider-" + Guid.NewGuid().ToString("N");
        var at = completedAt ?? DateTime.UtcNow.AddMinutes(-10);
        var fare = PricingTestData.Fare(TripServiceTier.Car, at);
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), riderId,
            PricingTestData.Pickup, PricingTestData.Dropoff, fare, at,
            TripServiceTier.Car, paymentMethod);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driverId, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driverId, reservation, 0, at.AddMinutes(2)));
        Assert.True(trip.RecordDriverArrived(driverId, reservation, 0, at.AddMinutes(3)));
        Assert.True(trip.MarkPaymentAuthorized(driverId, reservation, 0, "fixture-authorized-" + trip.TripId, at.AddMinutes(4)));
        Assert.True(trip.StartTrip(driverId, reservation, 0, at.AddMinutes(5)));
        Assert.True(trip.CompleteTrip(driverId, reservation, 0, at.AddMinutes(6)));
        await using (var db = new TripDbContext(TripOptions))
        {
            await new TripRepository(db).AddAsync(trip);
            if (tipMinor is { } tip)
            {
                db.Ratings.Add(TripRating.Create(trip.TripId, riderId, driverId, 5, tip, at.AddMinutes(7)));
                await db.SaveChangesAsync();
            }
        }
        return new(trip, reservation, driverId, riderId, fare.AmountMinor);
    }

    // The current assignment is round 1 (driver B) after Ride Rescue.
    private async Task<(CompletedSeed Current, Guid OldReservation, string OldDriverId)> SeedRescuedCompletedAsync(
        string paymentMethod = TripPaymentMethod.Cash, long? tipMinor = null)
    {
        var oldDriverId = "cash-old-driver-" + Guid.NewGuid().ToString("N");
        var newDriverId = "cash-new-driver-" + Guid.NewGuid().ToString("N");
        await RegisterDriverAsync(oldDriverId);
        await RegisterDriverAsync(newDriverId);
        var riderId = "cash-rider-" + Guid.NewGuid().ToString("N");
        var at = DateTime.UtcNow.AddMinutes(-30);
        var fare = PricingTestData.Fare(TripServiceTier.Car, at);
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), riderId,
            PricingTestData.Pickup, PricingTestData.Dropoff, fare, at,
            TripServiceTier.Car, paymentMethod);
        var oldReservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(oldDriverId, oldReservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(oldDriverId, oldReservation, 0, at.AddMinutes(2)));
        Assert.True(trip.StartRescue(oldDriverId, oldReservation, 0, at.AddMinutes(3)));
        Assert.True(trip.ConcludeRescueRelease(oldDriverId, oldReservation, 0, at.AddMinutes(4)));
        Assert.Equal(1, trip.MatchingRound);
        var newReservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(newDriverId, newReservation, 1, at.AddMinutes(5)));
        Assert.True(trip.RecordDriverAccepted(newDriverId, newReservation, 1, at.AddMinutes(6)));
        Assert.True(trip.RecordDriverArrived(newDriverId, newReservation, 1, at.AddMinutes(7)));
        Assert.True(trip.MarkPaymentAuthorized(newDriverId, newReservation, 1, "fixture-authorized-" + trip.TripId, at.AddMinutes(8)));
        Assert.True(trip.StartTrip(newDriverId, newReservation, 1, at.AddMinutes(9)));
        Assert.True(trip.CompleteTrip(newDriverId, newReservation, 1, at.AddMinutes(10)));
        await using (var db = new TripDbContext(TripOptions))
        {
            await new TripRepository(db).AddAsync(trip);
            if (tipMinor is { } tip)
            {
                db.Ratings.Add(TripRating.Create(trip.TripId, riderId, newDriverId, 5, tip, at.AddMinutes(11)));
                await db.SaveChangesAsync();
            }
        }
        return (new(trip, newReservation, newDriverId, riderId, fare.AmountMinor), oldReservation, oldDriverId);
    }

    private async Task SeedSimulatorCaptureAsync(
        Guid tripId, int matchingRound, string driverId, Guid reservationId,
        string status = "SUCCEEDED", bool captureResolved = true)
    {
        var now = DateTime.UtcNow;
        await using var db = new TripDbContext(TripOptions);
        db.Sagas.Add(new TripSaga
        {
            SagaId = Guid.NewGuid(),
            TripId = tripId,
            CurrentStep = "COMPLETED",
            Status = status,
            AuthorizationKey = $"fixture-auth-{tripId}-v{matchingRound}",
            CaptureKey = "trip:" + tripId + ":capture:v" + matchingRound,
            CaptureOperationId = Guid.NewGuid(),
            AuthorizationResolved = true,
            AuthorizationSucceeded = true,
            CaptureResolved = captureResolved,
            DriverId = driverId,
            ReservationId = reservationId,
            MatchingRound = matchingRound,
            CreatedAt = now,
            UpdatedAt = now,
        });
        await db.SaveChangesAsync();
    }

    private HttpClient Client(string subject, string role = "Driver", long epoch = 1)
    {
        var client = tripHost.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token(subject, role, epoch));
        return client;
    }

    private static async Task<JsonElement> JsonAsync(HttpResponseMessage response)
    {
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        return document.RootElement.Clone();
    }

    private object ConfirmBody(CompletedSeed seed, Guid operationId, long? collectedAmountMinor = null,
        Guid? reservationOverride = null, int? roundOverride = null, long? versionOverride = null) => new
    {
        operationId,
        reservationId = reservationOverride ?? seed.Reservation,
        matchingRound = roundOverride ?? seed.Trip.MatchingRound,
        expectedVersion = versionOverride ?? seed.Trip.Version,
        collectedAmountMinor,
    };

    private Task<HttpResponseMessage> ConfirmAsync(HttpClient client, CompletedSeed seed, Guid operationId,
        long? collectedAmountMinor = null, Guid? reservationOverride = null, int? roundOverride = null,
        long? versionOverride = null) =>
        client.PostAsJsonAsync($"driver/rides/{seed.Trip.TripId}/cash-collection",
            ConfirmBody(seed, operationId, collectedAmountMinor, reservationOverride, roundOverride, versionOverride));

    private async Task<int> CashRowCountAsync(Guid tripId)
    {
        await using var db = new TripDbContext(TripOptions);
        return await db.CashCollections.AsNoTracking().CountAsync(x => x.TripId == tripId);
    }

    private async Task<JsonElement> ReceiptAsync(HttpClient rider, Guid tripId)
    {
        using var response = await rider.GetAsync($"rides/{tripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return await JsonAsync(response);
    }

    private async Task<JsonElement> DriverSnapshotAsync(HttpClient driver, Guid tripId)
    {
        using var response = await driver.GetAsync($"driver/rides/{tripId}");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return await JsonAsync(response);
    }

    [Fact]
    public async Task Completed_unconfirmed_cash_trip_is_pending_collection_with_zero_charge_and_not_paid()
    {
        // The simulator's capture still exists for this CASH trip.
        var seed = await SeedCompletedAsync();
        await SeedSimulatorCaptureAsync(seed.Trip.TripId, seed.Trip.MatchingRound, seed.DriverId, seed.Reservation);
        using var rider = Client(seed.RiderId, "Rider");
        using var driver = Client(seed.DriverId);

        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        Assert.Equal("COMPLETED", receipt.GetProperty("state").GetString());
        Assert.Equal("CASH", receipt.GetProperty("paymentMethod").GetString());
        Assert.Equal("CASH_PENDING_COLLECTION",
            receipt.GetProperty("payment").GetProperty("status").GetString());
        Assert.Equal(0, receipt.GetProperty("fare").GetProperty("chargedMinor").GetInt64());
        Assert.False(receipt.TryGetProperty("cashCollection", out _));

        var snapshot = await DriverSnapshotAsync(driver, seed.Trip.TripId);
        Assert.Equal("COMPLETED", snapshot.GetProperty("state").GetString());
        Assert.Equal("CASH_PENDING_COLLECTION", snapshot.GetProperty("paymentStatus").GetString());
        Assert.Equal(seed.FareMinor, snapshot.GetProperty("fare").GetProperty("amountMinor").GetInt64());
        Assert.False(snapshot.TryGetProperty("cashCollection", out _));

        using var summary = await driver.GetAsync("driver/earnings/summary");
        Assert.Equal(HttpStatusCode.OK, summary.StatusCode);
        var earnings = await JsonAsync(summary);
        Assert.Equal(1, earnings.GetProperty("completedTrips").GetInt32());
        Assert.Equal(0, earnings.GetProperty("capturedTrips").GetInt32());

        using var membership = await rider.GetAsync("membership/me");
        Assert.Equal(HttpStatusCode.OK, membership.StatusCode);
        var stats = (await JsonAsync(membership)).GetProperty("stats");
        Assert.Equal(0, stats.GetProperty("completedTrips").GetInt32());
        Assert.Equal(0, stats.GetProperty("spendMinor").GetInt64());
        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));
    }

    [Fact]
    public async Task Valid_confirmation_writes_durable_row_and_updates_the_read_surfaces()
    {
        var seed = await SeedCompletedAsync(tipMinor: 15_000);
        using var rider = Client(seed.RiderId, "Rider");
        using var driver = Client(seed.DriverId);
        var operationId = Guid.NewGuid();

        using var confirmed = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, confirmed.StatusCode);
        Assert.Equal("Applied", confirmed.Headers.GetValues("X-Operation-Outcome").Single());
        var body = await JsonAsync(confirmed);
        Assert.Equal(seed.Trip.TripId, body.GetProperty("tripId").GetGuid());
        Assert.Equal("CASH_COLLECTED", body.GetProperty("paymentStatus").GetString());
        Assert.Equal(seed.FareMinor, body.GetProperty("cashCollection").GetProperty("collectedAmountMinor").GetInt64());
        Assert.Equal(seed.DriverId, body.GetProperty("cashCollection").GetProperty("confirmedByDriverId").GetString());

        // Durable attestation row with full audit identity (who/when/how much).
        await using (var db = new TripDbContext(TripOptions))
        {
            var row = await db.CashCollections.AsNoTracking().SingleAsync(x => x.TripId == seed.Trip.TripId);
            Assert.Equal(operationId, row.OperationId);
            Assert.Equal(seed.Reservation, row.ReservationId);
            Assert.Equal(seed.Trip.MatchingRound, row.MatchingRound);
            Assert.Equal(seed.DriverId, row.DriverId);
            Assert.Equal(seed.FareMinor, row.CollectedAmountMinor);
            Assert.Equal("VND", row.Currency);
            Assert.True(row.CollectedAt > DateTime.MinValue);
        }

        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        Assert.Equal("CASH_COLLECTED", receipt.GetProperty("payment").GetProperty("status").GetString());
        // chargedMinor is the attested amount (fare); the tip stays out of band.
        Assert.Equal(seed.FareMinor, receipt.GetProperty("fare").GetProperty("chargedMinor").GetInt64());
        Assert.Equal(seed.FareMinor + 15_000, receipt.GetProperty("fare").GetProperty("totalMinor").GetInt64());
        var cashCollection = receipt.GetProperty("cashCollection");
        Assert.Equal(seed.FareMinor, cashCollection.GetProperty("collectedAmountMinor").GetInt64());
        Assert.Equal(seed.DriverId, cashCollection.GetProperty("confirmedByDriverId").GetString());

        var snapshot = await DriverSnapshotAsync(driver, seed.Trip.TripId);
        Assert.Equal("CASH_COLLECTED", snapshot.GetProperty("paymentStatus").GetString());
        Assert.True(JsonElement.DeepEquals(body.GetProperty("cashCollection"), snapshot.GetProperty("cashCollection")));

        using var summary = await driver.GetAsync("driver/earnings/summary");
        var earnings = await JsonAsync(summary);
        Assert.Equal(1, earnings.GetProperty("completedTrips").GetInt32());
        Assert.Equal(1, earnings.GetProperty("capturedTrips").GetInt32());

        using var membership = await rider.GetAsync("membership/me");
        var stats = (await JsonAsync(membership)).GetProperty("stats");
        Assert.Equal(1, stats.GetProperty("completedTrips").GetInt32());
        Assert.Equal(seed.FareMinor, stats.GetProperty("spendMinor").GetInt64());
    }

    [Fact]
    public async Task Card_capture_is_current_assignment_scoped_and_charges_only_the_fare()
    {
        const long tip = 15_000;
        var (current, oldReservation, oldDriverId) = await SeedRescuedCompletedAsync(TripPaymentMethod.Card, tip);
        await SeedSimulatorCaptureAsync(current.Trip.TripId, 0, oldDriverId, oldReservation);
        using var rider = Client(current.RiderId, "Rider");
        using var driver = Client(current.DriverId);

        var receipt = await ReceiptAsync(rider, current.Trip.TripId);
        Assert.Equal("AUTHORIZED", receipt.GetProperty("payment").GetProperty("status").GetString());
        Assert.Equal(0, receipt.GetProperty("fare").GetProperty("chargedMinor").GetInt64());
        using var pending = await driver.GetAsync("driver/earnings/summary");
        Assert.Equal(HttpStatusCode.OK, pending.StatusCode);
        Assert.Equal(0, (await JsonAsync(pending)).GetProperty("capturedTrips").GetInt32());

        await SeedSimulatorCaptureAsync(current.Trip.TripId, current.Trip.MatchingRound, current.DriverId, current.Reservation);
        receipt = await ReceiptAsync(rider, current.Trip.TripId);
        Assert.Equal("CAPTURED", receipt.GetProperty("payment").GetProperty("status").GetString());
        var fare = receipt.GetProperty("fare");
        Assert.Equal(current.FareMinor, fare.GetProperty("chargedMinor").GetInt64());
        Assert.Equal(current.FareMinor + tip, fare.GetProperty("totalMinor").GetInt64());
        Assert.Equal("RECORDED_NOT_COLLECTED", fare.GetProperty("tipStatus").GetString());
        Assert.False(receipt.TryGetProperty("cashCollection", out _));
        using var captured = await driver.GetAsync("driver/earnings/summary");
        Assert.Equal(HttpStatusCode.OK, captured.StatusCode);
        Assert.Equal(1, (await JsonAsync(captured)).GetProperty("capturedTrips").GetInt32());
    }

    [Fact]
    public async Task Exact_replay_survives_host_restart_and_changed_confirmation_is_a_conflict()
    {
        var seed = await SeedCompletedAsync();
        var operationId = Guid.NewGuid();
        JsonElement recorded;
        using (var firstDriver = Client(seed.DriverId))
        using (var first = await ConfirmAsync(firstDriver, seed, operationId))
        {
            Assert.Equal(HttpStatusCode.OK, first.StatusCode);
            Assert.Equal("Applied", first.Headers.GetValues("X-Operation-Outcome").Single());
            recorded = (await JsonAsync(first)).GetProperty("cashCollection");
        }

        await tripHost.DisposeAsync();
        StartTripHost();

        using var driver = Client(seed.DriverId);
        using var rider = Client(seed.RiderId, "Rider");
        using var lostResponseRetry = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, lostResponseRetry.StatusCode);
        Assert.Equal("Replay", lostResponseRetry.Headers.GetValues("X-Operation-Outcome").Single());
        Assert.True(JsonElement.DeepEquals(recorded,
            (await JsonAsync(lostResponseRetry)).GetProperty("cashCollection")));

        using var again = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, again.StatusCode);
        Assert.Equal("Replay", again.Headers.GetValues("X-Operation-Outcome").Single());

        using var differentOperation = await ConfirmAsync(driver, seed, Guid.NewGuid());
        Assert.Equal(HttpStatusCode.Conflict, differentOperation.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT",
            (await JsonAsync(differentOperation)).GetProperty("code").GetString());

        using var differentAmount = await ConfirmAsync(driver, seed, operationId, seed.FareMinor + 1);
        Assert.Equal(HttpStatusCode.Conflict, differentAmount.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(differentAmount)).GetProperty("code").GetString());

        var otherTrip = await SeedCompletedAsync();
        using var otherDriver = Client(otherTrip.DriverId);
        using var reused = await ConfirmAsync(otherDriver, otherTrip, operationId);
        Assert.Equal(HttpStatusCode.Conflict, reused.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(reused)).GetProperty("code").GetString());
        Assert.Equal(0, await CashRowCountAsync(otherTrip.Trip.TripId));

        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));
        using var membership = await rider.GetAsync("membership/me");
        var stats = (await JsonAsync(membership)).GetProperty("stats");
        Assert.Equal(1, stats.GetProperty("completedTrips").GetInt32());
        Assert.Equal(seed.FareMinor, stats.GetProperty("spendMinor").GetInt64());
    }

    [Fact]
    public async Task Concurrent_confirmations_with_different_operations_serialize_to_one_fact()
    {
        // Idempotent by construction: the per-trip identity plus the
        // operation-scoped advisory lock serialize the race; exactly one
        // attestation wins and the loser reconciles with a conflict.
        var seed = await SeedCompletedAsync();
        using var driver = Client(seed.DriverId);

        var first = ConfirmAsync(driver, seed, Guid.NewGuid());
        var second = ConfirmAsync(driver, seed, Guid.NewGuid());
        var responses = await Task.WhenAll(first, second);

        var applied = responses.Count(r => r.StatusCode == HttpStatusCode.OK);
        var conflicts = responses.Count(r => r.StatusCode == HttpStatusCode.Conflict);
        Assert.Equal(1, applied);
        Assert.Equal(1, conflicts);
        foreach (var response in responses.Where(r => r.StatusCode == HttpStatusCode.Conflict))
            Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(response)).GetProperty("code").GetString());
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));
    }

    [Fact]
    public async Task Wrong_role_driver_or_session_cannot_confirm_collection()
    {
        var seed = await SeedCompletedAsync();
        var foreignDriver = "cash-foreign-driver-" + Guid.NewGuid().ToString("N");
        await RegisterDriverAsync(foreignDriver);

        using var rider = Client(seed.RiderId, "Rider");
        using var rejectedForRider = await rider.PostAsJsonAsync(
            $"driver/rides/{seed.Trip.TripId}/cash-collection",
            ConfirmBody(seed, Guid.NewGuid(), seed.FareMinor));
        Assert.Equal(HttpStatusCode.Forbidden, rejectedForRider.StatusCode);

        using var foreign = Client(foreignDriver);
        using var rejectedForForeign = await ConfirmAsync(foreign, seed, Guid.NewGuid(), seed.FareMinor);
        Assert.Equal(HttpStatusCode.NotFound, rejectedForForeign.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND", (await JsonAsync(rejectedForForeign)).GetProperty("code").GetString());

        using var staleSession = Client(seed.DriverId, epoch: 2);
        using var rejectedForStaleSession = await ConfirmAsync(staleSession, seed, Guid.NewGuid(), seed.FareMinor);
        Assert.Equal(HttpStatusCode.Forbidden, rejectedForStaleSession.StatusCode);
        Assert.Equal("DRIVER_SESSION_INVALID", (await JsonAsync(rejectedForStaleSession)).GetProperty("code").GetString());

        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));
    }

    [Fact]
    public async Task Superseded_rescue_driver_and_stale_assignment_are_fenced()
    {
        var (current, oldReservation, oldDriverId) = await SeedRescuedCompletedAsync();
        Assert.Equal(1, current.Trip.MatchingRound);

        using var oldDriver = Client(oldDriverId);
        using var superseded = await oldDriver.PostAsJsonAsync(
            $"driver/rides/{current.Trip.TripId}/cash-collection",
            new
            {
                operationId = Guid.NewGuid(),
                reservationId = oldReservation,
                matchingRound = 0,
                expectedVersion = current.Trip.Version,
            });
        Assert.Equal(HttpStatusCode.NotFound, superseded.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND", (await JsonAsync(superseded)).GetProperty("code").GetString());

        using var currentDriver = Client(current.DriverId);
        using var staleRound = await ConfirmAsync(currentDriver, current, Guid.NewGuid(),
            reservationOverride: oldReservation, roundOverride: 0);
        Assert.Equal(HttpStatusCode.Conflict, staleRound.StatusCode);
        Assert.Equal("STALE_ASSIGNMENT", (await JsonAsync(staleRound)).GetProperty("code").GetString());

        using var staleVersion = await ConfirmAsync(currentDriver, current, Guid.NewGuid(),
            versionOverride: current.Trip.Version - 1);
        Assert.Equal(HttpStatusCode.Conflict, staleVersion.StatusCode);
        Assert.Equal("STALE_VERSION", (await JsonAsync(staleVersion)).GetProperty("code").GetString());

        Assert.Equal(0, await CashRowCountAsync(current.Trip.TripId));
        using var applied = await ConfirmAsync(currentDriver, current, Guid.NewGuid());
        Assert.Equal(HttpStatusCode.OK, applied.StatusCode);
        Assert.Equal(1, await CashRowCountAsync(current.Trip.TripId));
    }

    [Fact]
    public async Task Active_card_and_cancelled_trips_reject_attestation_without_effect()
    {
        // An IN_PROGRESS CASH trip: the aggregate has no reverse transition,
        // so seed a fresh running trip through the public lifecycle.
        var at = DateTime.UtcNow.AddMinutes(-5);
        var fare = PricingTestData.Fare(TripServiceTier.Car, at);
        var runningId = "cash-driver-running-" + Guid.NewGuid().ToString("N");
        await RegisterDriverAsync(runningId);
        var running = Trip.Domain.Trip.Create(Guid.NewGuid(), "cash-rider-" + Guid.NewGuid().ToString("N"),
            PricingTestData.Pickup, PricingTestData.Dropoff, fare, at,
            TripServiceTier.Car, TripPaymentMethod.Cash);
        var runningReservation = Guid.NewGuid();
        Assert.True(running.RecordDriverReservation(runningId, runningReservation, 0, at.AddMinutes(1)));
        Assert.True(running.RecordDriverAccepted(runningId, runningReservation, 0, at.AddMinutes(2)));
        Assert.True(running.RecordDriverArrived(runningId, runningReservation, 0, at.AddMinutes(3)));
        Assert.True(running.MarkPaymentAuthorized(runningId, runningReservation, 0, "auth-" + running.TripId, at.AddMinutes(4)));
        Assert.True(running.StartTrip(runningId, runningReservation, 0, at.AddMinutes(5)));
        await using (var db = new TripDbContext(TripOptions)) await new TripRepository(db).AddAsync(running);

        using var driver = Client(runningId);
        using var activeRejected = await driver.PostAsJsonAsync(
            $"driver/rides/{running.TripId}/cash-collection",
            new
            {
                operationId = Guid.NewGuid(),
                reservationId = runningReservation,
                matchingRound = 0,
                expectedVersion = running.Version,
            });
        Assert.Equal(HttpStatusCode.Conflict, activeRejected.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(activeRejected)).GetProperty("code").GetString());

        var card = await SeedCompletedAsync(paymentMethod: TripPaymentMethod.Card, driverId: "cash-driver-card-" + Guid.NewGuid().ToString("N"));
        using var cardDriver = Client(card.DriverId);
        using var cardRejected = await ConfirmAsync(cardDriver, card, Guid.NewGuid());
        Assert.Equal(HttpStatusCode.Conflict, cardRejected.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(cardRejected)).GetProperty("code").GetString());

        var cancelledId = "cash-driver-cancel-" + Guid.NewGuid().ToString("N");
        await RegisterDriverAsync(cancelledId);
        var cancelled = Trip.Domain.Trip.Create(Guid.NewGuid(), "cash-rider-" + Guid.NewGuid().ToString("N"),
            PricingTestData.Pickup, PricingTestData.Dropoff, fare, at,
            TripServiceTier.Car, TripPaymentMethod.Cash);
        var cancelledReservation = Guid.NewGuid();
        Assert.True(cancelled.RecordDriverReservation(cancelledId, cancelledReservation, 0, at.AddMinutes(1)));
        Assert.True(cancelled.RecordDriverAccepted(cancelledId, cancelledReservation, 0, at.AddMinutes(2)));
        Assert.True(cancelled.CancelBeforeStart(at.AddMinutes(3)).Applied);
        await using (var db = new TripDbContext(TripOptions)) await new TripRepository(db).AddAsync(cancelled);
        using var cancelDriver = Client(cancelledId);
        using var cancelRejected = await cancelDriver.PostAsJsonAsync(
            $"driver/rides/{cancelled.TripId}/cash-collection",
            new
            {
                operationId = Guid.NewGuid(),
                reservationId = cancelledReservation,
                matchingRound = 0,
                expectedVersion = cancelled.Version,
            });
        Assert.Equal(HttpStatusCode.Conflict, cancelRejected.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(cancelRejected)).GetProperty("code").GetString());

        Assert.Equal(0, await CashRowCountAsync(running.TripId));
        Assert.Equal(0, await CashRowCountAsync(card.Trip.TripId));
        Assert.Equal(0, await CashRowCountAsync(cancelled.TripId));
    }

    [Fact]
    public async Task Mismatched_amount_is_a_conflict_and_full_amount_is_accepted()
    {
        // Only the frozen fare is eligible for collection. Tips are recorded separately.
        var seed = await SeedCompletedAsync(tipMinor: 15_000);
        using var driver = Client(seed.DriverId);

        using var shortByTip = await ConfirmAsync(driver, seed, Guid.NewGuid(),
            seed.FareMinor + 15_000);
        Assert.Equal(HttpStatusCode.Conflict, shortByTip.StatusCode);
        Assert.Equal("CASH_CONFIRMATION_CONFLICT", (await JsonAsync(shortByTip)).GetProperty("code").GetString());
        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));

        using var shortfall = await ConfirmAsync(driver, seed, Guid.NewGuid(), seed.FareMinor - 1);
        Assert.Equal(HttpStatusCode.Conflict, shortfall.StatusCode);
        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));

        using var exact = await ConfirmAsync(driver, seed, Guid.NewGuid(), seed.FareMinor);
        Assert.Equal(HttpStatusCode.OK, exact.StatusCode);
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));
    }

    [Fact]
    public async Task Validation_rejects_empty_operation_and_negative_amount()
    {
        var seed = await SeedCompletedAsync();
        using var driver = Client(seed.DriverId);

        using var emptyOperation = await driver.PostAsJsonAsync(
            $"driver/rides/{seed.Trip.TripId}/cash-collection",
            new
            {
                operationId = Guid.Empty,
                reservationId = seed.Reservation,
                matchingRound = 0,
                expectedVersion = seed.Trip.Version,
            });
        Assert.Equal(HttpStatusCode.BadRequest, emptyOperation.StatusCode);
        Assert.Equal("VALIDATION_FAILED", (await JsonAsync(emptyOperation)).GetProperty("code").GetString());

        using var negative = await ConfirmAsync(driver, seed, Guid.NewGuid(), -1);
        Assert.Equal(HttpStatusCode.BadRequest, negative.StatusCode);
        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));
    }
    // R1-O3 at the endpoint: the lost race on the rider_memberships primary key
    // happens INSIDE the cash-confirmation transaction, after the attestation row is
    // already written. EF's modification-batch savepoint recovers the transaction,
    // so the request completes as an applied fact instead of degrading to 503
    // UNKNOWN_OUTCOME, and the pre-recompute attestation is still committed.
    [Fact]
    public async Task Lost_race_on_membership_row_still_returns_applied_not_a_503()
    {
        var seed = await SeedCompletedAsync();
        var rivalUpdatedAt = DateTime.UtcNow.AddMinutes(-7);
        rivalMembership.Arm(tripConnection, seed.RiderId, MembershipTier.Bronze, rivalUpdatedAt);
        using var driver = Client(seed.DriverId);
        var operationId = Guid.NewGuid();

        using var confirmed = await ConfirmAsync(driver, seed, operationId);

        // A real 23505 was raised by PostgreSQL inside the ambient transaction.
        Assert.Equal(1, rivalMembership.PlantCount);
        Assert.Equal("23505", rivalMembership.ObservedSqlState);

        // The confirmation is an applied fact, not an indeterminate 503.
        Assert.Equal(HttpStatusCode.OK, confirmed.StatusCode);
        Assert.Equal("Applied", confirmed.Headers.GetValues("X-Operation-Outcome").Single());
        Assert.Equal("CASH_COLLECTED", (await JsonAsync(confirmed)).GetProperty("paymentStatus").GetString());
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));

        // Exactly one membership row survived: the committed winner, no duplicate.
        await using (var db = new TripDbContext(TripOptions))
        {
            var rows = await db.Memberships.AsNoTracking()
                .Where(x => x.RiderId == seed.RiderId).ToListAsync();
            Assert.Single(rows);
            Assert.Equal(MembershipTier.Bronze, rows[0].Tier);
            Assert.Equal(rivalUpdatedAt, rows[0].UpdatedAt, TimeSpan.FromMilliseconds(1));
        }

        // The attestation stays unique and immutable: replay returns the same fact.
        using var replay = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal("Replay", replay.Headers.GetValues("X-Operation-Outcome").Single());
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));
    }

    // R1-O4: the rollback direction. The membership recompute fails HARD after the
    // cash_collections row is already written inside the same transaction. Nothing
    // may persist, and the retry must then apply exactly once. Membership policy
    // validation failure is used because it escapes the handler's DbUpdateException
    // catch by construction, so the whole unit is genuinely rolled back rather than
    // recovered.
    [Fact]
    public async Task Membership_failure_rolls_back_the_whole_unit_and_the_retry_applies_exactly_once()
    {
        var seed = await SeedCompletedAsync();
        using var driver = Client(seed.DriverId);
        using var rider = Client(seed.RiderId, "Rider");
        var operationId = Guid.NewGuid();

        var membershipOptions = tripHost.Services.GetRequiredService<MembershipOptions>();
        var originalWindow = membershipOptions.WindowDays;
        membershipOptions.WindowDays = 0;
        try
        {
            using var failed = await ConfirmAsync(driver, seed, operationId);

            // The unit did not report success: the fault is a server-side
            // misconfiguration, surfaced as 500, never as an applied fact.
            Assert.Equal(HttpStatusCode.InternalServerError, failed.StatusCode);
            Assert.False(failed.Headers.Contains("X-Operation-Outcome"));

            // No persisted partial financial effect: no attestation fact at all.
            Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));
            await using (var db = new TripDbContext(TripOptions))
            {
                Assert.Equal(0, await db.CashCollections.AsNoTracking().CountAsync());
                Assert.Equal(0, await db.Memberships.AsNoTracking()
                    .CountAsync(x => x.RiderId == seed.RiderId));
            }
        }
        finally
        {
            membershipOptions.WindowDays = originalWindow;
        }

        // The read surface agrees: the rider holds no paid-trip qualification.
        using (var unqualified = await rider.GetAsync("membership/me"))
        {
            Assert.Equal(HttpStatusCode.OK, unqualified.StatusCode);
            var stats = (await JsonAsync(unqualified)).GetProperty("stats");
            Assert.Equal(0, stats.GetProperty("completedTrips").GetInt32());
            Assert.Equal(0, stats.GetProperty("spendMinor").GetInt64());
        }

        // Retry the same operation after the fault is gone: applied exactly once.
        using var retried = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, retried.StatusCode);
        Assert.Equal("Applied", retried.Headers.GetValues("X-Operation-Outcome").Single());
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));

        await using (var db = new TripDbContext(TripOptions))
        {
            Assert.Equal(1, await db.CashCollections.AsNoTracking().CountAsync());
            Assert.Equal(1, await db.Memberships.AsNoTracking()
                .CountAsync(x => x.RiderId == seed.RiderId));
        }

        using var qualified = await rider.GetAsync("membership/me");
        var qualifiedStats = (await JsonAsync(qualified)).GetProperty("stats");
        Assert.Equal(1, qualifiedStats.GetProperty("completedTrips").GetInt32());
        Assert.Equal(seed.FareMinor, qualifiedStats.GetProperty("spendMinor").GetInt64());
    }
    // R1-O4 variant: a membership STORE failure (the exception family a real
    // transport/store fault surfaces as) arriving AFTER the cash_collections row was
    // written inside the same transaction. Whichever recovery branch PostgreSQL and
    // EF take, the unit must never be partial, and the fact must never duplicate.
    [Fact]
    public async Task Membership_store_failure_never_leaves_a_partial_financial_unit()
    {
        var seed = await SeedCompletedAsync();
        failingMembership.Reason = "injected membership store failure (R1-O4 variant)";
        failingMembership.RemainingFailures = 1;
        using var driver = Client(seed.DriverId);
        var operationId = Guid.NewGuid();

        using var first = await ConfirmAsync(driver, seed, operationId);

        // A store failure during the membership write is NOT absorbed by the
        // handler's DbUpdateException recovery: it reaches the endpoint's
        // indeterminate-outcome branch, so the client is never told "applied".
        Assert.Equal(HttpStatusCode.ServiceUnavailable, first.StatusCode);
        var firstBody = await JsonAsync(first);
        Assert.Equal("UNKNOWN_OUTCOME", firstBody.GetProperty("code").GetString());
        Assert.Equal("RECONCILE_EXISTING", firstBody.GetProperty("retryDirective").GetString());
        Assert.False(first.Headers.Contains("X-Operation-Outcome"));

        // No partial financial effect: the attestation written before the failure
        // is rolled back with the membership update.
        Assert.Equal(0, await CashRowCountAsync(seed.Trip.TripId));
        await using (var db = new TripDbContext(TripOptions))
        {
            Assert.Equal(0, await db.CashCollections.AsNoTracking().CountAsync());
            Assert.Equal(0, await db.Memberships.AsNoTracking()
                .CountAsync(x => x.RiderId == seed.RiderId));
        }

        // Retry after the rollback applies exactly once, with no duplicate row.
        using var retried = await ConfirmAsync(driver, seed, operationId);
        Assert.Equal(HttpStatusCode.OK, retried.StatusCode);
        Assert.Equal("Applied", retried.Headers.GetValues("X-Operation-Outcome").Single());
        Assert.Equal(1, await CashRowCountAsync(seed.Trip.TripId));
        await using (var afterRetry = new TripDbContext(TripOptions))
        {
            Assert.Equal(1, await afterRetry.CashCollections.AsNoTracking().CountAsync());
            Assert.Equal(1, await afterRetry.Memberships.AsNoTracking()
                .CountAsync(x => x.RiderId == seed.RiderId));
        }
    }
    // A CASH trip can genuinely reach saga REQUIRES_REVIEW: StageAsync
    // (TripWorkflow.cs:178-211) issues capture and EnqueuePayment(:271) issues
    // AuthorizePayment with no payment-method gate, and the Payment service holds no
    // CASH special case. Because the CASH money-truth branch runs first in every read
    // surface, that condition used to be destroyed server-side. It is now reported
    // ADDITIVELY and the CASH paymentStatus is unchanged.
    [Fact]
    public async Task Completed_cash_trip_with_unresolved_capture_reports_review_required_and_keeps_cash_status()
    {
        var seed = await SeedCompletedAsync();
        await SeedSimulatorCaptureAsync(seed.Trip.TripId, seed.Trip.MatchingRound, seed.DriverId,
            seed.Reservation, status: "REQUIRES_REVIEW", captureResolved: false);
        using var rider = Client(seed.RiderId, "Rider");
        using var driver = Client(seed.DriverId);

        // Before attestation: cash money truth stays "pending collection", and the
        // unresolved capture is now visible instead of suppressed.
        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        var payment = receipt.GetProperty("payment");
        Assert.Equal("CASH_PENDING_COLLECTION", payment.GetProperty("status").GetString());
        Assert.True(payment.GetProperty("reviewRequired").GetBoolean());
        Assert.Contains("\"reviewRequired\":true", receipt.GetRawText());

        var snapshot = await DriverSnapshotAsync(driver, seed.Trip.TripId);
        Assert.Equal("CASH_PENDING_COLLECTION", snapshot.GetProperty("paymentStatus").GetString());
        Assert.True(snapshot.GetProperty("reviewRequired").GetBoolean());
        Assert.Contains("\"reviewRequired\":true", snapshot.GetRawText());

        // Attesting to the fare moves only the money truth, never the review flag.
        using var confirmed = await ConfirmAsync(driver, seed, Guid.NewGuid());
        Assert.Equal(HttpStatusCode.OK, confirmed.StatusCode);

        receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        payment = receipt.GetProperty("payment");
        Assert.Equal("CASH_COLLECTED", payment.GetProperty("status").GetString());
        Assert.True(payment.GetProperty("reviewRequired").GetBoolean());

        // The per-trip earnings history carries the same condition.
        using var trips = await driver.GetAsync("driver/earnings/trips");
        Assert.Equal(HttpStatusCode.OK, trips.StatusCode);
        var item = (await JsonAsync(trips)).GetProperty("items")[0];
        Assert.Equal("CASH_COLLECTED", item.GetProperty("paymentStatus").GetString());
        Assert.True(item.GetProperty("reviewRequired").GetBoolean());
    }

    // A normal completed CASH trip: the additive flag is present and false, and the
    // money truth is exactly what it was before the change.
    [Fact]
    public async Task Normal_completed_cash_trip_reports_review_required_false()
    {
        var seed = await SeedCompletedAsync();
        await SeedSimulatorCaptureAsync(seed.Trip.TripId, seed.Trip.MatchingRound, seed.DriverId,
            seed.Reservation);
        using var rider = Client(seed.RiderId, "Rider");
        using var driver = Client(seed.DriverId);

        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        var payment = receipt.GetProperty("payment");
        Assert.Equal("CASH_PENDING_COLLECTION", payment.GetProperty("status").GetString());
        Assert.False(payment.GetProperty("reviewRequired").GetBoolean());
        Assert.Contains("\"reviewRequired\":false", receipt.GetRawText());

        var snapshot = await DriverSnapshotAsync(driver, seed.Trip.TripId);
        Assert.Equal("CASH_PENDING_COLLECTION", snapshot.GetProperty("paymentStatus").GetString());
        Assert.False(snapshot.GetProperty("reviewRequired").GetBoolean());
    }

    // An ordinary CARD trip is unaffected: its paymentStatus is still derived from the
    // saga capture as before, and the additive flag reports no review.
    [Fact]
    public async Task Ordinary_card_trip_keeps_its_captured_status_and_reports_no_review()
    {
        var seed = await SeedCompletedAsync(paymentMethod: TripPaymentMethod.Card);
        await SeedSimulatorCaptureAsync(seed.Trip.TripId, seed.Trip.MatchingRound, seed.DriverId,
            seed.Reservation);
        using var rider = Client(seed.RiderId, "Rider");
        using var driver = Client(seed.DriverId);

        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        var payment = receipt.GetProperty("payment");
        Assert.Equal("CAPTURED", payment.GetProperty("status").GetString());
        Assert.False(payment.GetProperty("reviewRequired").GetBoolean());

        var snapshot = await DriverSnapshotAsync(driver, seed.Trip.TripId);
        Assert.Equal("CAPTURED", snapshot.GetProperty("paymentStatus").GetString());
        Assert.False(snapshot.GetProperty("reviewRequired").GetBoolean());
    }
}
