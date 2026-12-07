extern alias DriverSvc;
extern alias GatewaySvc;
extern alias PaymentSvc;

using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text.Json;
using DriverDb = DriverSvc::Driver.Infrastructure.Persistence.DriverDbContext;
using DriverApp = DriverSvc::Driver.Application;
using DriverPersistence = DriverSvc::Driver.Infrastructure.Persistence;
using DriverMessaging = DriverSvc::Driver.Messaging;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Trip.Api;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Testcontainers.RabbitMq;

namespace Trip.Tests.Integration;

// Real Kestrel HTTP + production JWT validator + disposable PostgreSQL schemas.
// The issuer exists only in this test assembly; no production credential is issued.
[Collection(TripDatabaseCollection.Name)]
public sealed class DriverRuntimeHttpTests(TripPostgresFixture postgres) : IAsyncLifetime
{
    private readonly string key = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    private readonly string driverId = "runtime-" + Guid.NewGuid().ToString("N");
    private const string Session = "runtime-test-session";
    private WebApplicationFactory<Program> tripHost = null!;
    private WebApplicationFactory<DriverSvc::Program> driverHost = null!;
    private HttpClient trip = null!;
    private HttpClient driver = null!;
    private string tripConnection = "";
    private DbContextOptions<TripDbContext> TripOptions => new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(tripConnection).Options;
    private DbContextOptions<DriverDb> driverOptions = null!;
    private string driverConnection = "";
    private Dictionary<string, string?> settings = null!;
    private int dropNextCompletion;
    private Func<Task>? beforeRelease;
    private readonly JsonSerializerOptions json = new(JsonSerializerDefaults.Web);

    private Dictionary<string, string?> Config() => new()
    {
        ["Authentication:Issuer"] = "runtime-test-issuer", ["Authentication:Audience"] = "runtime-test-api",
        ["Authentication:SigningKey"] = key, ["ServiceIdentity:TripServiceSubject"] = "runtime-test-trip",
        ["ServiceIdentity:DriverServiceSubject"] = "runtime-test-driver",
        ["DriverAuthority:BearerToken"] = Token("runtime-test-trip", "TripService"),
        ["TripAuthority:BearerToken"] = Token("runtime-test-driver", "DriverService")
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
        return new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken("runtime-test-issuer", "runtime-test-api",
            claims, expires: DateTime.UtcNow.AddMinutes(10), signingCredentials: new SigningCredentials(new SymmetricSecurityKey(System.Text.Encoding.UTF8.GetBytes(key)), SecurityAlgorithms.HmacSha256)));
    }

    public async Task InitializeAsync()
    {
        tripConnection = await CreateSchemaConnectionAsync("runtime_trip_");
        await using (var db = new TripDbContext(TripOptions)) await db.Database.MigrateAsync();
        driverConnection = await CreateSchemaConnectionAsync("runtime_driver_");
        driverOptions = new DbContextOptionsBuilder<DriverDb>().UseNpgsql(driverConnection).Options;
        await using (var db = new DriverDb(driverOptions)) await db.Database.MigrateAsync();
        settings = Config();
        settings["ConnectionStrings:DriverDatabase"] = driverConnection;
        settings["Cleanup:Enabled"] = "true";
        settings["ConnectionStrings:TripDatabase"] = tripConnection;
        driverHost = CreateDriverHost();
        driverHost.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        driver = driverHost.CreateClient();
        settings["DriverAuthority:BaseUrl"] = driver.BaseAddress!.ToString();
        tripHost = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(s => {
                s.AddDbContext<TripDbContext>(o => o.UseNpgsql(tripConnection));
                // Retain the production cleanup DI graph, pump the worker deterministically.
                var cleanup = s.SingleOrDefault(d => d.ServiceType == typeof(IHostedService) && d.ImplementationType == typeof(TripCleanupExecutor));
                if (cleanup is not null) s.Remove(cleanup);
                s.AddHttpClient("DriverAuthority").AddHttpMessageHandler(() => new CompletionResponseLoss(() => Interlocked.Exchange(ref dropNextCompletion, 0) == 1));
                s.AddHttpClient("DriverAuthority").AddHttpMessageHandler(() => new BeforeRelease(async () =>
                {
                    var callback = beforeRelease;
                    beforeRelease = null;
                    if (callback is not null) await callback();
                }));
            });
        });
        tripHost.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        trip = tripHost.CreateClient();
        driverHost.Services.GetRequiredService<IConfiguration>()["TripAuthority:BaseUrl"] = trip.BaseAddress!.ToString();
        driver.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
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

    private WebApplicationFactory<DriverSvc::Program> CreateDriverHost()
    {
        return new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b =>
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
    }

    public async Task DisposeAsync()
    {
        trip.Dispose(); driver.Dispose();
        await tripHost.DisposeAsync(); await driverHost.DisposeAsync();
        // The collection owns the disposable PostgreSQL container, including schemas.
    }

    private sealed class UnexercisedProjection : DriverApp.IDriverReservationProjection
    {
        public Task<DriverApp.ReservationProjectionOutcome> RefreshAsync(string id, DriverSvc::Driver.Domain.DriverStatus status, int version, CancellationToken ct) =>
            Task.FromResult(new DriverApp.ReservationProjectionOutcome(DriverApp.ReservationProjectionResult.Degraded, "redis-not-exercised-by-this-test"));
    }

    private async Task<(Trip.Domain.Trip Trip, Guid Reservation)> SeedAsync(bool ready = false, bool running = false)
    {
        var now = DateTime.UtcNow;
        var resource = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-" + Guid.NewGuid(), new GeoPoint(10, 106),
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
        if (ready || running)
        {
            resource.RecordDriverReservation(driverId, reservation, 0, now);
            resource.RecordDriverAccepted(driverId, reservation, 0, now);
            resource.MarkPaymentAuthorized(driverId, reservation, 0, "fixture-authorized-" + resource.TripId, now);
            if (running)
            {
                // Canonical IN_PROGRESS fixture, not a live pickup/PIN verification.
                resource.StartTrip(driverId, reservation, 0, now);
                await using var db = new DriverDb(driverOptions);
                await using var seedTransaction = await db.Database.BeginTransactionAsync();
                await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE drivers SET status = 'ON_TRIP', version = 2 WHERE driver_id = {driverId}");
                await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE driver_reservation_history SET started_at = reserved_at, version_at_start = 2, start_expected_version = 1, start_source = 'canonical-running-fixture', start_operation_id = {Guid.NewGuid()}, start_lineage_present = false WHERE reservation_id = {reservation}");
                await seedTransaction.CommitAsync();
            }
        }
        await using (var db = new TripDbContext(TripOptions)) await new TripRepository(db).AddAsync(resource);
        return (resource, reservation);
    }

    [Fact]
    public async Task Start_is_blocked_and_Driver_reads_and_commands_enforce_actor_session_and_assignment()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        var body = new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, resource.Version);
        var route = $"driver/rides/{resource.TripId}";
        Assert.Equal(HttpStatusCode.OK, (await trip.GetAsync(route)).StatusCode);
        var response = await trip.PostAsJsonAsync(route + "/start", body);
        Assert.Equal(HttpStatusCode.PreconditionFailed, response.StatusCode);
        Assert.Equal("PICKUP_VERIFICATION_REQUIRED", (await response.Content.ReadFromJsonAsync<ErrorEnvelope>())!.Code);
        Assert.Equal(HttpStatusCode.Conflict, (await trip.PostAsJsonAsync(route + "/start", body with { ReservationId = Guid.NewGuid() })).StatusCode);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId, epoch: 0));
        // Since c3d00d0 an approved Driver may READ an assigned trip with a
        // stale session (read-only projection); the session fence still guards
        // every mutation, so assert the stale-session command is rejected.
        Assert.Equal(HttpStatusCode.OK, (await trip.GetAsync(route)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await trip.PostAsJsonAsync(route + "/start", body with { OperationId = Guid.NewGuid() })).StatusCode);
        var foreignDriver = "foreign-" + Guid.NewGuid().ToString("N");
        await using (var foreign = new DriverDb(driverOptions))
        {
            var now = DateTime.UtcNow;
            foreign.Drivers.Add(DriverPersistence.DriverRecord.Available(foreignDriver, 0, now));
            await foreign.SaveChangesAsync();
            await foreign.Database.ExecuteSqlInterpolatedAsync($"UPDATE drivers SET session_epoch = 1, lifecycle_session_id = {Session}, lifecycle_sequence_no = -1, lifecycle_message_id = {Guid.NewGuid().ToString()}, lifecycle_captured_at = {now}, lifecycle_command = 'SESSION_RECOVERY' WHERE driver_id = {foreignDriver}");
        }
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(foreignDriver));
        Assert.Equal(HttpStatusCode.NotFound, (await trip.GetAsync(route)).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await trip.PostAsJsonAsync(route + "/start", new
        { body.OperationId, body.ReservationId, body.MatchingRound, body.ExpectedVersion, DriverId = driverId })).StatusCode);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId, "Rider"));
        Assert.Equal(HttpStatusCode.Forbidden, (await trip.PostAsJsonAsync(route + "/start", body)).StatusCode);
        trip.DefaultRequestHeaders.Authorization = null;
        Assert.Equal(HttpStatusCode.Unauthorized, (await trip.GetAsync(route)).StatusCode);
        var internalRequest = new DriverRuntimeCommand(Guid.NewGuid(), resource.TripId, driverId, reservation, 0, 1, "runtime");
        Assert.Equal(HttpStatusCode.Forbidden, (await driver.PostAsJsonAsync("internal/driver/trips/start", internalRequest)).StatusCode);
        driver.DefaultRequestHeaders.Authorization = new("Bearer", Token("wrong-service", "TripService"));
        Assert.Equal(HttpStatusCode.Forbidden, (await driver.PostAsJsonAsync("internal/driver/trips/start", internalRequest)).StatusCode);
        driver.DefaultRequestHeaders.Authorization = new("Bearer", Token("runtime-test-trip", "TripService"));
        Assert.Equal(HttpStatusCode.PreconditionFailed, (await driver.PostAsJsonAsync("internal/driver/trips/start", internalRequest)).StatusCode);
        await using var db = new TripDbContext(TripOptions);
        Assert.Equal("READY_TO_START", (await db.Trips.SingleAsync(x => x.TripId == resource.TripId)).State);
        Assert.False(await db.DriverOperations.AnyAsync(x => x.TripId == resource.TripId));
    }

    [Fact]
    public async Task Arrival_is_current_assignment_session_guarded_and_exposed_in_snapshot()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        var body = new DriverTripEndpoints.CommandBody(
            Guid.NewGuid(), reservation, 0, resource.Version);
        var route = $"driver/rides/{resource.TripId}";

        using var arrived = await trip.PostAsJsonAsync(route + "/arrived", body);
        Assert.Equal(HttpStatusCode.OK, arrived.StatusCode);
        Assert.Equal("Applied", arrived.Headers.GetValues("X-Operation-Outcome").Single());
        var bodyJson = await arrived.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("DRIVER_ARRIVED", bodyJson.GetProperty("state").GetString());
        Assert.Equal(JsonValueKind.String, bodyJson.GetProperty("arrivedAt").ValueKind);

        using var replay = await trip.PostAsJsonAsync(route + "/arrived", body);
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal("Replay", replay.Headers.GetValues("X-Operation-Outcome").Single());

        using var stale = await trip.PostAsJsonAsync(route + "/arrived",
            body with { OperationId = Guid.NewGuid(), ExpectedVersion = resource.Version });
        Assert.Equal(HttpStatusCode.Conflict, stale.StatusCode);

        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId, "Rider"));
        Assert.Equal(HttpStatusCode.Forbidden,
            (await trip.PostAsJsonAsync(route + "/arrived",
                body with { OperationId = Guid.NewGuid(), ExpectedVersion = body.ExpectedVersion + 1 })).StatusCode);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
    }

    // Production pickup-challenge seeding for the Start-ordering proofs: the
    // challenge is created through the production factory + host protector
    // exactly as RecordDriverReservationHandler issues it for a fresh
    // assignment, then persisted with the aggregate.
    private async Task<(Guid ChallengeId, string Pin)> AttachChallengeAsync(Guid tripId)
    {
        const string pin = "417293";
        await using var db = new TripDbContext(TripOptions);
        var trip = await new TripRepository(db).GetAsync(tripId)
            ?? throw new InvalidOperationException("seeded trip missing");
        var challenge = PickupChallengeFactory.Create(trip, DateTime.UtcNow,
            tripHost.Services.GetRequiredService<PickupPinProtector>(), pin);
        trip.AttachPickupChallenge(challenge.ChallengeId);
        db.PickupChallenges.Add(challenge);
        await new TripRepository(db).SaveAsync(trip);
        return (challenge.ChallengeId, pin);
    }

    // Canonical ordering (docs/06 §7.3 #3; domain proof
    // ProductParityDomainTests.Arrival_AfterPayment_IsAllowed_AndStartStillRequiresAuthorization):
    // payment authorizes BEFORE arrival, arrival advances READY_TO_START ->
    // DRIVER_ARRIVED, and an authorized DRIVER_ARRIVED trip with a verified
    // current pickup challenge must start through the production endpoint
    // exactly like the READY_TO_START ordering.
    [Fact]
    public async Task Start_FromAuthorizedDriverArrived_WithVerifiedPickup_AppliesStart()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        var (challengeId, pin) = await AttachChallengeAsync(resource.TripId);
        var route = $"driver/rides/{resource.TripId}";

        using (var arrived = await trip.PostAsJsonAsync(route + "/arrived",
            new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, resource.Version)))
        {
            Assert.Equal(HttpStatusCode.OK, arrived.StatusCode);
            var arrivedJson = await arrived.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_ARRIVED", arrivedJson.GetProperty("state").GetString());
        }

        using (var verified = await trip.PostAsJsonAsync(route + "/pickup/verify",
            new { ChallengeId = challengeId, Pin = pin }))
        {
            Assert.Equal(HttpStatusCode.OK, verified.StatusCode);
            var verifiedJson = await verified.Content.ReadFromJsonAsync<JsonElement>();
            Assert.True(verifiedJson.GetProperty("verified").GetBoolean());
        }

        long arrivedVersion;
        using (var read = await trip.GetAsync(route))
        {
            Assert.Equal(HttpStatusCode.OK, read.StatusCode);
            arrivedVersion = (await read.Content.ReadFromJsonAsync<JsonElement>())
                .GetProperty("statusVersion").GetInt64();
        }

        var startOperation = Guid.NewGuid();
        using var started = await trip.PostAsJsonAsync(route + "/start",
            new DriverTripEndpoints.CommandBody(startOperation, reservation, 0, arrivedVersion));
        Assert.Equal(HttpStatusCode.OK, started.StatusCode);
        Assert.Equal("Applied", started.Headers.GetValues("X-Operation-Outcome").Single());
        var startedJson = await started.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("IN_PROGRESS", startedJson.GetProperty("state").GetString());

        // Duplicate start with the same logical operation replays without a
        // second transition; a different operation on the running trip is a
        // conflict (no re-start of an IN_PROGRESS trip).
        using (var replay = await trip.PostAsJsonAsync(route + "/start",
            new DriverTripEndpoints.CommandBody(startOperation, reservation, 0, arrivedVersion)))
        {
            Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
            Assert.Equal("Replay", replay.Headers.GetValues("X-Operation-Outcome").Single());
        }
        using (var restart = await trip.PostAsJsonAsync(route + "/start",
            new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, arrivedVersion + 1)))
        {
            Assert.Equal(HttpStatusCode.Conflict, restart.StatusCode);
        }

        // Authoritative final state, not just the HTTP result: exactly one
        // durable Start operation, one legal transition, no duplicate effect.
        await using var db = new TripDbContext(TripOptions);
        var row = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId);
        Assert.Equal("IN_PROGRESS", row.State);
        Assert.True(row.IsPaymentAuthorized);
        var startOps = await db.DriverOperations.AsNoTracking()
            .Where(x => x.TripId == resource.TripId && x.Kind == "Start").ToListAsync();
        Assert.Single(startOps);
    }

    // The payment prerequisite is untouched by the arrival-ordering repair:
    // a DRIVER_ARRIVED trip whose payment never authorized still cannot start.
    [Fact]
    public async Task Start_FromDriverArrived_WithoutPaymentAuthorization_IsConflict()
    {
        var (resource, reservation) = await SeedAsync();
        resource.RecordDriverReservation(driverId, reservation, 0, DateTime.UtcNow);
        resource.RecordDriverAccepted(driverId, reservation, 0, DateTime.UtcNow);
        await using (var db = new TripDbContext(TripOptions))
        {
            await new TripRepository(db).SaveAsync(resource);
        }
        var (challengeId, pin) = await AttachChallengeAsync(resource.TripId);
        var route = $"driver/rides/{resource.TripId}";

        using (var arrived = await trip.PostAsJsonAsync(route + "/arrived",
            new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, resource.Version)))
        {
            Assert.Equal(HttpStatusCode.OK, arrived.StatusCode);
            var arrivedJson = await arrived.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("DRIVER_ARRIVED", arrivedJson.GetProperty("state").GetString());
        }

        using (var verified = await trip.PostAsJsonAsync(route + "/pickup/verify",
            new { ChallengeId = challengeId, Pin = pin }))
        {
            Assert.Equal(HttpStatusCode.OK, verified.StatusCode);
        }

        using var started = await trip.PostAsJsonAsync(route + "/start",
            new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, resource.Version + 1));
        Assert.Equal(HttpStatusCode.Conflict, started.StatusCode);
        Assert.Equal("START_CONFLICT",
            (await started.Content.ReadFromJsonAsync<ErrorEnvelope>())!.Code);

        await using var checkDb = new TripDbContext(TripOptions);
        var row = await checkDb.Trips.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId);
        Assert.Equal("DRIVER_ARRIVED", row.State);
        Assert.False(row.IsPaymentAuthorized);
        Assert.False(await checkDb.DriverOperations.AsNoTracking()
            .AnyAsync(x => x.TripId == resource.TripId && x.Kind == "Start"));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Acceptance_commits_one_fact_then_real_broker_redelivery_advances_Saga_once(bool finalDecline)
    {
        var (resource, reservation) = await SeedAsync();
        var command = new DriverSvc::Driver.Api.DriverRuntimeEndpoints.AcceptanceBody(Guid.NewGuid(), reservation, 0, 1, resource.TripId.ToString());
        Assert.Equal(HttpStatusCode.BadRequest, (await driver.PostAsJsonAsync($"driver/trips/{resource.TripId}/accept",
            command with { CorrelationId = new string('界', 128) })).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await driver.PostAsJsonAsync($"driver/trips/{resource.TripId}/accept", command)).StatusCode);
        Assert.Equal("Replay", (await (await driver.PostAsJsonAsync($"driver/trips/{resource.TripId}/accept", command)).Content.ReadFromJsonAsync<DriverRuntimeResult>())!.Outcome);
        Assert.Equal(HttpStatusCode.Conflict, (await driver.PostAsJsonAsync($"driver/trips/{resource.TripId}/accept", command with { ReservationId = Guid.NewGuid() })).StatusCode);
        await using var driverDb = new DriverDb(driverOptions);
        var accepted = await driverDb.Outbox.SingleAsync(x => x.MessageType == "DriverAccepted");
        Assert.NotEqual(command.OperationId, accepted.MessageId);
        Assert.Equal(2, accepted.AggregateVersion);
        await using var rabbit = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await rabbit.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(rabbit.GetConnectionString()) }.CreateConnectionAsync();
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection, default);
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        // Simulate producer crash/restart: reconstruct the relay from committed rows.
        var store = new DriverPersistence.DriverOutboxStore(driverOptions, TimeProvider.System, new(5, TimeSpan.FromSeconds(30), TimeSpan.FromSeconds(1)));
        var relay = new DriverMessaging.DriverFactRelay(store);
        Assert.True(await relay.DispatchOneAsync(publisher.PublishAsync, default));
        Assert.True(await relay.DispatchOneAsync(publisher.PublishAsync, default));
        Assert.False(await relay.DispatchOneAsync(publisher.PublishAsync, default));
        var handler = new TripMessageHandler(TripOptions);
        var first = await channel.BasicGetAsync("trip.driver.events.v1", false);
        var second = await channel.BasicGetAsync("trip.driver.events.v1", false);
        Assert.NotNull(first); Assert.NotNull(second);
        var firstFact = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(first.Body.Span, json)!;
        var reserved = firstFact.MessageType == "DriverReserved" ? first : second;
        var delivery = firstFact.MessageType == "DriverAccepted" ? first : second;
        // At-least-once transport provides no source-order guarantee.
        if (firstFact.MessageType == "DriverAccepted")
            await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(firstFact, default));
        await handler.HandleAsync(JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(reserved.Body.Span, json)!, default);
        await channel.BasicAckAsync(reserved.DeliveryTag, false);
        var fact = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(delivery.Body.Span, json)!;
        Assert.Equal(accepted.MessageId, fact.MessageId);
        Assert.Equal(command.OperationId, fact.Payload.GetProperty("operationId").GetGuid());
        await handler.HandleAsync(fact, default);
        await channel.CloseAsync(); // commit before ACK; real broker must redeliver.
        await using var replayChannel = await connection.CreateChannelAsync();
        var replay = await replayChannel.BasicGetAsync("trip.driver.events.v1", false);
        Assert.NotNull(replay); Assert.True(replay.Redelivered);
        await new TripMessageHandler(TripOptions).HandleAsync(JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(replay.Body.Span, json)!, default);
        await replayChannel.BasicAckAsync(replay.DeliveryTag, false);
        await using var tripDb = new TripDbContext(TripOptions);
        Assert.Equal("PAYMENT_AUTH_PENDING", (await tripDb.Sagas.SingleAsync(x => x.TripId == resource.TripId)).CurrentStep);
        Assert.Equal(1, await tripDb.Outbox.CountAsync(x => x.AggregateId == resource.TripId && x.MessageType == "AuthorizePayment"));
        Assert.Equal(1, await tripDb.MessageReceipts.CountAsync(x => x.MessageId == accepted.MessageId));
        Assert.Equal(1, await driverDb.RuntimeOperations.CountAsync());
        var before = (await tripDb.Sagas.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).StepVersion;
        var malformedId = Guid.NewGuid();
        await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(fact with
        {
            MessageId = malformedId,
            Payload = JsonSerializer.SerializeToElement(new TripIntegrationFact(resource.TripId, 0, driverId, reservation), json)
        }, default));
        Assert.False(await tripDb.MessageReceipts.AnyAsync(x => x.MessageId == malformedId));
        foreach (var invalid in new[]
        {
            new TripIntegrationFact(resource.TripId, 1, driverId, reservation, OperationId: Guid.NewGuid()),
            new TripIntegrationFact(resource.TripId, 0, driverId, Guid.NewGuid(), OperationId: Guid.NewGuid())
        })
            await handler.HandleAsync(fact with { MessageId = Guid.NewGuid(), AggregateVersion = 3,
                Payload = JsonSerializer.SerializeToElement(invalid, json) }, default);
        Assert.Equal(before, (await tripDb.Sagas.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).StepVersion);
        Assert.Equal(reservation, (await tripDb.Trips.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).ReservationId);
        // Continue through actual C persistence/outbox and the same real broker.
        await using var paymentSource = NpgsqlDataSource.Create(await CreateSchemaConnectionAsync("runtime_payment_"));
        await using (var paymentConnection = await paymentSource.OpenConnectionAsync())
        {
            await using var setup = paymentConnection.CreateCommand();
            setup.CommandText = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql"));
            await setup.ExecuteNonQueryAsync();
        }
        var authorization = await tripDb.Outbox.SingleAsync(x => x.AggregateId == resource.TripId && x.MessageType == "AuthorizePayment");
        var paymentEnvelope = new MessageEnvelopeV1<PaymentSvc::Payment.PaymentMessage>(authorization.MessageId,
            authorization.MessageType, authorization.SchemaVersion, authorization.OccurredAt, authorization.CorrelationId,
            authorization.CausationId, authorization.AggregateId.ToString("D"), authorization.AggregateVersion,
            JsonSerializer.Deserialize<PaymentSvc::Payment.PaymentMessage>(authorization.Payload, json)!);
        var paymentRepository = new PaymentSvc::Payment.Persistence.PaymentRepository(paymentSource);
        if (finalDecline)
        {
            // Use C's real deterministic simulator to commit final decline for
            // the exact key before command redelivery; never invent a result fact.
            await paymentRepository.ExecuteAsync(paymentEnvelope.Payload.OperationKey, resource.TripId,
                PaymentSvc::Payment.Domain.PaymentOperationType.Authorize, resource.Fare.AmountMinor, resource.Fare.Currency,
                PaymentSvc::Payment.Domain.PaymentProviderMode.Decline, DateTimeOffset.UtcNow);
        }
        Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(authorization.Exchange, authorization.RoutingKey, paymentEnvelope, default));
        var paymentDelivery = await replayChannel.BasicGetAsync("payment.commands.v1", false);
        Assert.NotNull(paymentDelivery);
        var receivedPayment = JsonSerializer.Deserialize<MessageEnvelopeV1<PaymentSvc::Payment.PaymentMessage>>(paymentDelivery.Body.Span, json)!;
        var paymentHandler = new PaymentSvc::Payment.PaymentMessageHandler(paymentRepository);
        await paymentHandler.HandleAsync(receivedPayment, default);
        await paymentHandler.HandleAsync(receivedPayment, default);
        await replayChannel.BasicAckAsync(paymentDelivery.DeliveryTag, false);
        Assert.True(await new PaymentSvc::Payment.Persistence.PaymentOutbox(paymentSource).DispatchOneAsync(
            (message, ct) => publisher.PublishAsync(RabbitTopologyV1.EventsExchange, "payment.result", message, ct), default));
        var paymentResult = await replayChannel.BasicGetAsync("trip.payment.events.v1", false);
        Assert.NotNull(paymentResult);
        var paymentFact = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(paymentResult.Body.Span, json)!;
        await handler.HandleAsync(paymentFact, default);
        await handler.HandleAsync(paymentFact, default);
        await replayChannel.BasicAckAsync(paymentResult.DeliveryTag, false);
        if (!finalDecline)
        {
            Assert.Equal("READY_TO_START", (await tripDb.Trips.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).State);
            var authorized = await (await trip.GetAsync($"driver/rides/{resource.TripId}")).Content.ReadFromJsonAsync<TripSnapshotDto>();
            Assert.Equal("AUTHORIZED", authorized!.PaymentStatus);
            Assert.Equal(HttpStatusCode.PreconditionFailed, (await trip.PostAsJsonAsync($"driver/rides/{resource.TripId}/start",
                new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, authorized.StatusVersion))).StatusCode);
        }
        else
        {
            Assert.Equal("COMPENSATING", (await tripDb.Sagas.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).Status);
            using var executor = ActivatorUtilities.CreateInstance<TripCleanupExecutor>(tripHost.Services);
            var drain = await executor.RunOnceAsync(default);
            Assert.Equal(1, drain.Completed);
            Assert.True(await new DriverMessaging.DriverFactRelay(store).DispatchOneAsync(publisher.PublishAsync, default));
            var releaseDelivery = await replayChannel.BasicGetAsync("trip.driver.events.v1", false);
            Assert.NotNull(releaseDelivery);
            await handler.HandleAsync(JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(releaseDelivery.Body.Span, json)!, default);
            await replayChannel.BasicAckAsync(releaseDelivery.DeliveryTag, false);
            Assert.Equal("CANCELLED", (await tripDb.Trips.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).State);
            Assert.Equal("COMPENSATED", (await tripDb.Sagas.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).Status);
            Assert.Equal("AVAILABLE", (await driverDb.Drivers.AsNoTracking().SingleAsync(x => x.DriverId == driverId)).Status);
            var cleanup = await tripDb.CleanupIntents.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId);
            Assert.NotNull(cleanup.ConfirmedAt);
            Assert.Equal(reservation.ToString("D"), cleanup.Identity);
        }

    }

    [Fact]
    public async Task Complete_from_canonical_running_fixture_replays_and_recovers_after_lost_Driver_response()
    {
        var (resource, reservation) = await SeedAsync(running: true);
        var operation = Guid.NewGuid();
        var body = new DriverTripEndpoints.CommandBody(operation, reservation, 0, resource.Version);
        Assert.Equal(HttpStatusCode.Conflict, (await trip.PostAsJsonAsync($"driver/rides/{resource.TripId}/complete",
            body with { ReservationId = Guid.NewGuid() })).StatusCode);
        driver.DefaultRequestHeaders.Authorization = new("Bearer", Token("runtime-test-trip", "TripService"));
        Assert.Equal(HttpStatusCode.Conflict, (await driver.PostAsJsonAsync("internal/driver/reservations/release",
            new DriverRuntimeCommand(Guid.NewGuid(), resource.TripId, driverId, reservation, 0, 2, "release-on-trip"))).StatusCode);
        dropNextCompletion = 1;
        var response = await trip.PostAsJsonAsync($"driver/rides/{resource.TripId}/complete", body);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("COMPLETED", (await response.Content.ReadFromJsonAsync<TripSnapshotDto>())!.State);
        Assert.Equal(HttpStatusCode.OK, (await trip.PostAsJsonAsync($"driver/rides/{resource.TripId}/complete", body)).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await trip.PostAsJsonAsync($"driver/rides/{resource.TripId}/complete", body with { OperationId = Guid.NewGuid() })).StatusCode);
        await using var db = new TripDbContext(TripOptions);
        var op = await db.DriverOperations.SingleAsync(x => x.OperationId == operation);
        Assert.Equal("PENDING", op.Status);
        // The delegating handler dropped the actual successful B response after commit.
        using (var scope = tripHost.Services.CreateScope())
            Assert.Equal("CONFIRMED", await scope.ServiceProvider.GetRequiredService<TripDriverDispatch>().DispatchAsync(operation, default));
        await using var driverDb = new DriverDb(driverOptions);
        var driverRow = await driverDb.Drivers.SingleAsync(x => x.DriverId == driverId);
        Assert.Equal("AVAILABLE", driverRow.Status); Assert.Equal(3, driverRow.Version);
        Assert.Equal(operation, (await driverDb.ReservationHistory.SingleAsync(x => x.ReservationId == reservation)).CompletionOperationId);
        Assert.Equal("COMPLETED", (await db.Trips.SingleAsync(x => x.TripId == resource.TripId)).State);
        var snapshot = await (await trip.GetAsync($"driver/rides/{resource.TripId}")).Content.ReadFromJsonAsync<TripSnapshotDto>();
        Assert.Equal("CASH_PENDING_COLLECTION", snapshot!.PaymentStatus);
        Assert.Null(snapshot.CashCollection);
    }

    [Fact]
    public async Task Release_retries_same_durable_command_and_cannot_release_a_new_reservation()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(resource.RiderId, "Rider"));
        Assert.Equal(HttpStatusCode.OK, (await trip.PostAsJsonAsync($"rides/{resource.TripId}/cancel",
            new CreateRideEndpoints.CancelBody(resource.Version))).StatusCode);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        var authority = tripHost.Services.GetRequiredService<IDriverReleaseAuthority>();
        Assert.IsType<RuntimeDriverReleaseAuthority>(authority);
        var config = tripHost.Services.GetRequiredService<IConfiguration>();
        var address = config["DriverAuthority:BaseUrl"];
        var port = driver.BaseAddress!.Port;
        driver.Dispose();
        await driverHost.DisposeAsync();
        Assert.IsType<DriverReleaseVerdict.Unknown>(await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));
        driverHost = CreateDriverHost();
        driverHost.UseKestrel(o => o.Listen(IPAddress.Loopback, port));
        driver = driverHost.CreateClient();
        driverHost.Services.GetRequiredService<IConfiguration>()["TripAuthority:BaseUrl"] = trip.BaseAddress!.ToString();
        driver.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        Assert.Equal(address, driver.BaseAddress!.ToString());
        // Acceptance commits after A prepared a release at version 1 but before
        // its HTTP dispatch. The exact pre-start compensation must still win.
        beforeRelease = async () => Assert.Equal(HttpStatusCode.OK, (await driver.PostAsJsonAsync($"driver/trips/{resource.TripId}/accept",
            new DriverSvc::Driver.Api.DriverRuntimeEndpoints.AcceptanceBody(TripOutboxMessage.Identity(resource.TripId, "driver-release/" + reservation.ToString("D")),
                reservation, 0, 1, resource.TripId.ToString()))).StatusCode);
        Assert.IsType<DriverReleaseVerdict.ReplayAlreadyReleased>(await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));
        await using var db = new TripDbContext(TripOptions);
        var op = await db.DriverOperations.SingleAsync(x => x.TripId == resource.TripId);
        var immutable = op.CommandJson;
        Assert.IsType<DriverReleaseVerdict.ReplayAlreadyReleased>(await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));
        await using var driverDb = new DriverDb(driverOptions);
        Assert.Equal("AVAILABLE", (await driverDb.Drivers.SingleAsync(x => x.DriverId == driverId)).Status);
        Assert.Equal(3, (await driverDb.Drivers.AsNoTracking().SingleAsync(x => x.DriverId == driverId)).Version);
        var reserve = new DriverApp.ReserveDriverService(driverOptions, TimeProvider.System, new UnexercisedProjection());
        var newer = Guid.NewGuid();
        Assert.IsType<DriverApp.ReserveDriverOutcome.Reserved>(await reserve.ReserveAsync(new(driverId, Guid.NewGuid(), newer, 3, new(0, "new-assignment", null))));
        Assert.IsType<DriverReleaseVerdict.ReplayAlreadyReleased>(await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));
        Assert.Equal(newer, (await driverDb.Drivers.AsNoTracking().SingleAsync(x => x.DriverId == driverId)).ReservationId);
        Assert.Equal(immutable, (await db.DriverOperations.AsNoTracking().SingleAsync(x => x.TripId == resource.TripId)).CommandJson);
    }

    [Fact]
    public async Task Release_of_a_reservation_the_driver_no_longer_holds_settles_instead_of_retrying_forever()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(resource.RiderId, "Rider"));
        Assert.Equal(HttpStatusCode.OK, (await trip.PostAsJsonAsync($"rides/{resource.TripId}/cancel",
            new CreateRideEndpoints.CancelBody(resource.Version))).StatusCode);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        var authority = tripHost.Services.GetRequiredService<IDriverReleaseAuthority>();

        // The Driver released this reservation through its own offer-expiry path before any
        // Trip release was prepared, so the row no longer holds it and no Release operation
        // exists. This is the production state that parked the obligation as UNKNOWN on every
        // attempt until the retry budget was exhausted.
        await using (var driverDb = new DriverDb(driverOptions))
        {
            await driverDb.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE drivers SET status = 'AVAILABLE', reservation_id = NULL, reserved_trip_id = NULL, version = version + 1 WHERE driver_id = {driverId}");
            await driverDb.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE driver_reservation_history SET released_at = {DateTime.UtcNow}, release_reason = 'expired' WHERE reservation_id = {reservation}");
        }
        await using (var db = new TripDbContext(TripOptions))
            Assert.Empty(await db.DriverOperations.AsNoTracking().Where(x => x.Kind == "Release" && x.TripId == resource.TripId).ToListAsync());

        Assert.IsType<DriverReleaseVerdict.ReplayAlreadyReleased>(
            await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));

        // Post-condition: settling the obligation must not dispatch a release. If the authority
        // had prepared and dispatched one, this row would exist even though the verdict matched.
        await using (var db = new TripDbContext(TripOptions))
            Assert.Empty(await db.DriverOperations.AsNoTracking().Where(x => x.Kind == "Release" && x.TripId == resource.TripId).ToListAsync());
        await using (var driverDb = new DriverDb(driverOptions))
            Assert.Equal("AVAILABLE", (await driverDb.Drivers.SingleAsync(x => x.DriverId == driverId)).Status);
    }

    [Fact]
    public async Task Release_authority_answer_404_is_terminal_not_conclusive_and_cannot_advance_rescue()
    {
        // A Driver authority answering HTTP 404 is also what a missing route or a version skew
        // produces, so it must never be read as proof that the release took effect: no
        // Completed settlement, no ConfirmedAt (the conclusive-release gate TripWorkflow reads
        // to advance a rescue) and no Release operation may be prepared or dispatched.
        var (resource, reservation) = await SeedAsync(ready: true);
        trip.DefaultRequestHeaders.Authorization = new("Bearer", Token(resource.RiderId, "Rider"));
        Assert.Equal(HttpStatusCode.OK, (await trip.PostAsJsonAsync($"rides/{resource.TripId}/cancel",
            new CreateRideEndpoints.CancelBody(resource.Version))).StatusCode);
        var authoritySettings = Config();
        authoritySettings["ConnectionStrings:TripDatabase"] = tripConnection;
        authoritySettings["Cleanup:Enabled"] = "true";
        authoritySettings["DriverAuthority:BaseUrl"] = "https://driver.invalid/";
        await using var authorityHost = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in authoritySettings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(authoritySettings));
            b.ConfigureTestServices(s =>
            {
                s.AddDbContext<TripDbContext>(o => o.UseNpgsql(tripConnection));
                // Every Driver-authority hop answers 404, so a release dispatch could not
                // accidentally succeed either.
                s.AddHttpClient("DriverAuthority").ConfigurePrimaryHttpMessageHandler(() => new NotFoundAuthorityFixture());
            });
        });
        var authority = authorityHost.Services.GetRequiredService<IDriverReleaseAuthority>();
        Assert.IsType<DriverReleaseVerdict.NotFound>(
            await authority.ReleaseAsync(new(driverId, resource.TripId, reservation), default));
        await using (var db = new TripDbContext(TripOptions))
        {
            Assert.Empty(await db.DriverOperations.AsNoTracking().Where(x => x.Kind == "Release" && x.TripId == resource.TripId).ToListAsync());
            var intent = await db.CleanupIntents.AsNoTracking().SingleAsync(x =>
                x.TripId == resource.TripId && x.Kind == "ReleaseReservation" && x.Identity == reservation.ToString("D"));
            Assert.Null(intent.ConfirmedAt);
        }
    }

    private sealed class NotFoundAuthorityFixture : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound)
            {
                Content = new System.Net.Http.StringContent("{\"code\":\"NotFound\"}")
            });
    }

    private sealed class BeforeRelease(Func<Task> callback) : DelegatingHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            if (request.RequestUri!.AbsolutePath.EndsWith("/release")) await callback();
            return await base.SendAsync(request, ct);
        }
    }

    private sealed class CompletionResponseLoss(Func<bool> drop) : DelegatingHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var response = await base.SendAsync(request, ct);
            if (request.RequestUri!.AbsolutePath.EndsWith("/complete") && response.IsSuccessStatusCode && drop())
            {
                response.Dispose();
                throw new HttpRequestException("Test fault: response lost after real Driver commit.");
            }
            return response;
        }
    }

    private sealed class AssignmentFixture(DriverAssignmentState state) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) => Task.FromResult(
            new HttpResponseMessage(HttpStatusCode.OK) { Content = JsonContent.Create(state) });
    }

    [Fact]
    public async Task Gateway_forwards_authenticated_Driver_requests_to_Trip_and_keeps_internal_authority_private()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        var gatewaySettings = Config();
        gatewaySettings["Services:TripBaseUrl"] = trip.BaseAddress!.ToString();
        gatewaySettings["Services:DriverBaseUrl"] = driver.BaseAddress!.ToString();
        await using var gateway = new WebApplicationFactory<GatewaySvc::Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in gatewaySettings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(gatewaySettings));
        });
        gateway.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        using var client = gateway.CreateClient();
        var path = $"driver/rides/{resource.TripId}";
        const string earningsPath = "driver/earnings/trips?limit=1";
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync(path)).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync(earningsPath)).StatusCode);
        client.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        client.DefaultRequestHeaders.Add("X-Driver-Id", "untrusted-driver");
        var snapshot = await (await client.GetAsync(path)).Content.ReadFromJsonAsync<TripSnapshotDto>();
        Assert.Equal(driverId, snapshot!.AssignedDriverId);
        using var earnings = await client.GetAsync(earningsPath);
        Assert.Equal(HttpStatusCode.OK, earnings.StatusCode);
        var history = await earnings.Content.ReadFromJsonAsync<DriverEarningsEndpoints.DriverEarningsTripsPageDto>();
        Assert.Empty(history!.Items);
        Assert.Equal(HttpStatusCode.PreconditionFailed, (await client.PostAsJsonAsync(path + "/start",
            new DriverTripEndpoints.CommandBody(Guid.NewGuid(), reservation, 0, resource.Version))).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("internal/driver/anything/assignment")).StatusCode);
        client.DefaultRequestHeaders.Authorization = new("Bearer", Token("runtime-test-trip", "TripService"));
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(path)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(earningsPath)).StatusCode);
    }

    [Fact]
    public async Task Production_Start_has_no_pickup_fixture_or_client_boolean_bypass()
    {
        var (resource, reservation) = await SeedAsync(ready: true);
        var settings = Config();
        settings["ConnectionStrings:TripDatabase"] = tripConnection;
        settings["DriverAuthority:BaseUrl"] = "https://driver.invalid/";
        await using var production = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Production");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(s =>
            {
                s.AddDbContext<TripDbContext>(o => o.UseNpgsql(tripConnection));
                // Trusted assignment fixture only. There is no fixture pickup provider.
                s.AddHttpClient("DriverAuthority").ConfigurePrimaryHttpMessageHandler(() => new AssignmentFixture(
                    new(driverId, "RESERVED", 1, resource.TripId, reservation, 0, 1, Session)));
            });
        });
        production.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        using var client = production.CreateClient();
        client.DefaultRequestHeaders.Authorization = new("Bearer", Token(driverId));
        var response = await client.PostAsJsonAsync($"driver/rides/{resource.TripId}/start", new
        {
            operationId = Guid.NewGuid(), reservationId = reservation, matchingRound = 0,
            expectedVersion = resource.Version, pickupVerified = true, pickupChallengeId = Guid.NewGuid()
        });
        Assert.Equal(HttpStatusCode.PreconditionFailed, response.StatusCode);
        Assert.Equal("PICKUP_VERIFICATION_REQUIRED", (await response.Content.ReadFromJsonAsync<ErrorEnvelope>())!.Code);
        await using var db = new TripDbContext(TripOptions);
        Assert.Equal("READY_TO_START", (await db.Trips.SingleAsync(x => x.TripId == resource.TripId)).State);
        Assert.False(await db.DriverOperations.AnyAsync(x => x.TripId == resource.TripId));
    }
}
