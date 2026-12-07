extern alias DriverSvc;
extern alias MatchingSvc;
extern alias TripSvc;

using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using DotNet.Testcontainers.Builders;
using DotNet.Testcontainers.Containers;
using DriverSvc::Driver.Infrastructure;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.EntityFrameworkCore;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using RabbitMQ.Client;
using RideHailing.Messaging;
using StackExchange.Redis;
using Testcontainers.PostgreSql;
using TripSvc::Trip.Infrastructure.Persistence;
using TripSvc::Trip.Messaging;

namespace DriverMatching.Integration;

/// <summary>
/// One real Ride Rescue round trip: Rider CreateRide, ordinary Matching round 0,
/// the authenticated Driver rescue command, the Trip cleanup executor's exact
/// release dispatch over the real Driver authority, conclusive
/// DriverReservationReleased evidence, the Trip replacement admission and
/// outbox command, Matching's replacement consumer and Trip precheck, the new
/// pickup challenge, and the replacement Driver's acceptance.
///
/// Every dependency is the production implementation over real PostgreSQL,
/// Redis and RabbitMQ. The only non-produced input is the Payment authorization
/// result, which is delivered through the production Trip message handler as the
/// exact C wire contract (the Payment service is outside this fixture's scope and
/// is verified separately by the Payment test project).
/// </summary>
public sealed partial class RescueReplacementProductionFixture : IAsyncLifetime
{
    private const string Issuer = "rescue-e2e-issuer";
    private const string Audience = "rescue-e2e-api";
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private IContainer broker = null!;
    private readonly string brokerPassword = Guid.NewGuid().ToString("N");
    private WebApplicationFactory<TripSvc::Program> tripHost = null!;
    private WebApplicationFactory<DriverSvc::Program> driverHost = null!;
    private WebApplicationFactory<MatchingSvc::Program> matchingHost = null!;
    private string unreachableTripConnection = "";
    private WebApplicationFactory<TripSvc::Program> unreachableHost = null!;
    public SharedRedisHost Redis { get; } = new();
    public HttpClient Trip { get; private set; } = null!;
    public HttpClient Driver { get; private set; } = null!;
    public HttpClient Matching { get; private set; } = null!;
    public HttpClient UnreachableTrip { get; private set; } = null!;
    public string Key { get; } = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    public DbContextOptions<TripDbContext> TripOptions { get; private set; } = null!;
    public DbContextOptions<DriverDbContext> DriverOptions { get; private set; } = null!;
    public DbContextOptions<MatchingDbContext> MatchingOptions { get; private set; } = null!;
    private string tripConnection = "", driverConnection = "", matchingConnection = "";

    public async Task InitializeAsync()
    {
        await postgres.StartAsync();
        var admin = Resolve(postgres.GetConnectionString());
        tripConnection = await CreateDatabaseAsync(admin, "rescue_trip");
        driverConnection = await CreateDatabaseAsync(admin, "rescue_driver");
        matchingConnection = await CreateDatabaseAsync(admin, "rescue_matching");
        unreachableTripConnection = await CreateDatabaseAsync(admin, "rescue_trip_isolated");
        TripOptions = Options<TripDbContext>(tripConnection);
        DriverOptions = Options<DriverDbContext>(driverConnection);
        MatchingOptions = Options<MatchingDbContext>(matchingConnection);
        await Redis.InitializeAsync();

        broker = new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", "rescue_e2e")
            .WithEnvironment("RABBITMQ_DEFAULT_PASS", brokerPassword)
            .WithPortBinding(5672, true)
            .WithPortBinding(15672, true)
            .WithWaitStrategy(Wait.ForUnixContainer().UntilMessageIsLogged("Server startup complete"))
            .Build();
        await broker.StartAsync();
        await DeclareTopologyAsync();

        var common = new Dictionary<string, string?>
        {
            ["Authentication:Issuer"] = Issuer,
            ["Authentication:Audience"] = Audience,
            ["Authentication:SigningKey"] = Key,
            ["ServiceIdentity:TripServiceSubject"] = "trip-service",
            ["ServiceIdentity:DriverServiceSubject"] = "driver-service",
            ["ServiceIdentity:MatchingServiceSubject"] = "matching-service",
            ["Messaging:Enabled"] = "true",
            ["Messaging:Host"] = BrokerHost,
            ["Messaging:Port"] = BrokerPort.ToString(),
            ["Messaging:VirtualHost"] = "/",
            ["Messaging:Username"] = "rescue_e2e",
            ["Messaging:Password"] = brokerPassword,
            ["Messaging:Tls"] = "false",
        };

        driverHost = CreateDriverHost(common);
        Driver = Start(driverHost);
        await WaitReadyAsync(Driver, "driver");

        tripHost = CreateTripHost(common);
        Trip = Start(tripHost);
        await WaitReadyAsync(Trip, "trip");

        var matchingSettings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:MatchingDatabase"] = matchingConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Matching:Ordinary:Enabled"] = "true",
            ["Matching:Ordinary:PollMilliseconds"] = "250",
            ["Matching:Ordinary:BatchSize"] = "20",
            ["Matching:Ordinary:MaxStartsPerPass"] = "20",
            ["Matching:Ordinary:PassBudgetSeconds"] = "30",
            ["Matching:ReplacementAuthority:Enabled"] = "true",
            ["TripReplacementAuthority:BaseUrl"] = Trip.BaseAddress!.ToString(),
            ["TripReplacementAuthority:BearerToken"] = Token("matching-service", "MatchingService"),
            ["CandidateStartAuthority:BaseUrl"] = Trip.BaseAddress!.ToString(),
            ["CandidateStartAuthority:BearerToken"] = Token("matching-service", "MatchingService"),
            ["DriverReservationAuthority:BaseUrl"] = Driver.BaseAddress!.ToString(),
            ["DriverReservationAuthority:BearerToken"] = Token("matching-service", "MatchingService"),
        };
        matchingHost = CreateMatchingHost(matchingSettings);
        Matching = Start(matchingHost);
        await WaitReadyAsync(Matching, "matching");

        // Isolated Trip host whose Driver authority cannot be reached: the exact
        // release stays UNKNOWN (a real transport failure, not a stub).
        unreachableHost = CreateUnreachableTripHost(common);
        UnreachableTrip = Start(unreachableHost);
        await WaitReadyAsync(UnreachableTrip, "trip-isolated");
    }

    private string BrokerHost => Environment.GetEnvironmentVariable("RABBIT_TEST_HOST") ?? broker.Hostname;
    private int BrokerPort => broker.GetMappedPublicPort(5672);

    // The rescue deployment mode: the rescue command and the replacement
    // authority endpoint are mapped, the cleanup executor dispatches the exact
    // release with the authenticated Trip identity, and Matching's precheck is
    // answered with Driver's exact historical release evidence.
    private WebApplicationFactory<TripSvc::Program> CreateTripHost(Dictionary<string, string?> common)
    {
        var settings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:TripDatabase"] = tripConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Cleanup:Enabled"] = "true",
            ["Cleanup:PollIntervalSeconds"] = "1",
            ["Cleanup:RetryDelaySeconds"] = "1",
            ["DriverRuntime:RecoveryEnabled"] = "false",
            ["DriverOfferSweeper:Enabled"] = "false",
            ["MatchingAdmission:Enabled"] = "true",
            ["ReplacementTransport:Enabled"] = "true",
            ["DriverAuthority:BaseUrl"] = DriverBaseUrl(),
            ["DriverAuthority:BearerToken"] = Token("trip-service", "TripService"),
            ["DriverReplacementEvidence:BaseUrl"] = DriverBaseUrl(),
            ["DriverReplacementEvidence:BearerToken"] = Token("trip-service", "TripService"),
        };
        return new WebApplicationFactory<TripSvc::Program>().WithWebHostBuilder(b => Configure(b, settings));
    }

    private WebApplicationFactory<TripSvc::Program> CreateUnreachableTripHost(Dictionary<string, string?> common)
    {
        // Port 9 on loopback refuses connections: the cleanup executor's release
        // dispatch surfaces a genuine UNKNOWN dependency outcome.
        const string unreachable = "http://127.0.0.1:9/";
        var settings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:TripDatabase"] = unreachableTripConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Messaging:Enabled"] = "false",
            ["Cleanup:Enabled"] = "true",
            ["Cleanup:PollIntervalSeconds"] = "1",
            ["Cleanup:RetryDelaySeconds"] = "1",
            ["DriverRuntime:RecoveryEnabled"] = "false",
            ["DriverOfferSweeper:Enabled"] = "false",
            ["MatchingAdmission:Enabled"] = "false",
            ["ReplacementTransport:Enabled"] = "true",
            ["DriverAuthority:BaseUrl"] = unreachable,
            ["DriverAuthority:BearerToken"] = Token("trip-service", "TripService"),
            ["DriverReplacementEvidence:BaseUrl"] = unreachable,
            ["DriverReplacementEvidence:BearerToken"] = Token("trip-service", "TripService"),
        };
        return new WebApplicationFactory<TripSvc::Program>().WithWebHostBuilder(b => Configure(b, settings));
    }

    private WebApplicationFactory<DriverSvc::Program> CreateDriverHost(Dictionary<string, string?> common)
    {
        var settings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:DriverDatabase"] = driverConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["DriverFactRelay:Enabled"] = "true",
            ["IsolatedOutboxRelay:Enabled"] = "false",
            ["MatchingReservation:Enabled"] = "true",
        };
        return new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b =>
        {
            Configure(b, settings);
            b.ConfigureTestServices(services =>
            {
                var mux = services.SingleOrDefault(d => d.ServiceType == typeof(IConnectionMultiplexer));
                if (mux is not null) services.Remove(mux);
                var updater = services.SingleOrDefault(d => d.ServiceType == typeof(DriverProjectionUpdater));
                if (updater is not null) services.Remove(updater);
                services.AddSingleton<IConnectionMultiplexer>(Redis.Mux);
                services.AddSingleton(new DriverProjectionUpdater(Redis.Mux, new DriverProjectionRedisOptions()));
            });
        });
    }

    private WebApplicationFactory<MatchingSvc::Program> CreateMatchingHost(Dictionary<string, string?> settings) =>
        new WebApplicationFactory<MatchingSvc::Program>().WithWebHostBuilder(b =>
        {
            Configure(b, settings);
            b.ConfigureTestServices(services =>
            {
                var mux = services.SingleOrDefault(d => d.ServiceType == typeof(IConnectionMultiplexer));
                if (mux is not null) services.Remove(mux);
                services.AddSingleton<IConnectionMultiplexer>(Redis.Mux);
            });
        });

    private static void Configure(IWebHostBuilder builder, Dictionary<string, string?> settings)
    {
        builder.UseEnvironment("Development");
        foreach (var setting in settings) builder.UseSetting(setting.Key, setting.Value);
        builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(settings));
    }

    private static HttpClient Start<T>(WebApplicationFactory<T> host) where T : class
    {
        host.UseKestrel(options => options.Listen(IPAddress.Loopback, 0));
        return host.CreateClient();
    }

    private string DriverBaseUrl() => Driver.BaseAddress!.ToString();

    /// <summary>Trip host whose Driver authority cannot be reached.</summary>
    public WebApplicationFactory<TripSvc::Program> IsolatedHost => unreachableHost;
    public DbContextOptions<TripDbContext> IsolatedTripOptions() => Options<TripDbContext>(unreachableTripConnection);

    private async Task DeclareTopologyAsync()
    {
        var factory = new ConnectionFactory
        {
            HostName = BrokerHost, Port = BrokerPort, VirtualHost = "/",
            UserName = "rescue_e2e", Password = brokerPassword, AutomaticRecoveryEnabled = false
        };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
    }

    public async Task<(string DriverId, string Session, string Token)> OnlineDriverAsync(double lat, double lon)
    {
        var driverId = "rescue-driver-" + Guid.NewGuid().ToString("N");
        await using (var db = new DriverDbContext(DriverOptions))
        {
            db.Drivers.Add(DriverRecord.Create(driverId, DriverRowStatuses.Offline, 0, null, null, DateTime.UtcNow));
            await db.SaveChangesAsync();
        }
        var session = "session-" + Guid.NewGuid().ToString("N");
        var token = Token(driverId, "Driver", 0, session);
        using var response = await Send(Driver, HttpMethod.Post, "/driver/go-online", new
        {
            deviceSessionId = session, sequenceNo = 0, messageId = Guid.NewGuid().ToString(),
            lat, lon, capturedAt = DateTime.UtcNow, accuracyMeters = 5.0, sessionEpoch = 0
        }, token);
        if (response.StatusCode != HttpStatusCode.OK)
            throw new Xunit.Sdk.XunitException($"GoOnline failed: {response.StatusCode} {await response.Content.ReadAsStringAsync()}");
        for (var attempt = 0; attempt < 100; attempt++)
        {
            if (await Redis.Db.HashExistsAsync(Redis.MetaKey(driverId), "derivedStatus")) break;
            await Task.Delay(50);
        }
        return (driverId, session, token);
    }

    public string Token(string subject, string role, long epoch = 0, string? session = null)
    {
        var claims = new List<Claim> { new("sub", subject), new("role", role) };
        if (role == "Driver")
            claims.Add(new Claim("driverApproved", "true"));
        if (session is not null)
        {
            claims.Add(new Claim("driver_session_epoch", epoch.ToString()));
            claims.Add(new Claim("driver_session_id", session));
        }
        return new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken(Issuer, Audience, claims,
            expires: DateTime.UtcNow.AddMinutes(10),
            signingCredentials: new SigningCredentials(new SymmetricSecurityKey(Encoding.UTF8.GetBytes(Key)),
                SecurityAlgorithms.HmacSha256)));
    }

    public static async Task<HttpResponseMessage> Send(HttpClient client, HttpMethod method, string path,
        object? body, string? token, string? idempotencyKey = null)
    {
        var request = new HttpRequestMessage(method, path);
        if (token is not null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (idempotencyKey is not null) request.Headers.Add("Idempotency-Key", idempotencyKey);
        if (body is not null) request.Content = JsonContent.Create(body);
        return await client.SendAsync(request);
    }

    public static async Task<JsonElement> JsonAsync(HttpResponseMessage response)
    {
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        return document.RootElement.Clone();
    }

    public static async Task<JsonElement> WaitForTripAsync(HttpClient trip, Guid tripId, string state, string token)
    {
        JsonElement last = default;
        for (var attempt = 0; attempt < 240; attempt++)
        {
            using var response = await Send(trip, HttpMethod.Get, $"/rides/{tripId}", null, token);
            if (response.IsSuccessStatusCode)
            {
                last = await JsonAsync(response);
                if (last.GetProperty("state").GetString() == state) return last;
            }
            await Task.Delay(250);
        }
        throw new Xunit.Sdk.XunitException($"Trip {tripId} did not reach {state}; last={last}");
    }

    public static async Task<JsonElement> WaitForTripRoundAsync(HttpClient trip, Guid tripId, int round,
        string state, string token)
    {
        JsonElement last = default;
        for (var attempt = 0; attempt < 240; attempt++)
        {
            using var response = await Send(trip, HttpMethod.Get, $"/rides/{tripId}", null, token);
            if (response.IsSuccessStatusCode)
            {
                last = await JsonAsync(response);
                if (last.GetProperty("state").GetString() == state &&
                    last.GetProperty("matchingRound").GetInt32() == round) return last;
            }
            await Task.Delay(250);
        }
        throw new Xunit.Sdk.XunitException($"Trip {tripId} did not reach round {round}/{state}; last={last}");
    }

    public static async Task WaitReadyAsync(HttpClient client, string name)
    {
        string? last = null;
        for (var attempt = 0; attempt < 240; attempt++)
        {
            using var response = await client.GetAsync("/health/ready");
            last = await response.Content.ReadAsStringAsync();
            if (response.IsSuccessStatusCode) return;
            await Task.Delay(250);
        }
        throw new Xunit.Sdk.XunitException($"{name} did not become ready: {last}");
    }

    /// <summary>
    /// Delivers the authoritative Payment authorization result for one Trip
    /// logical effect through the production Trip consumer. Identity is the
    /// documented C wire contract: messageId == envelope id, operationId ==
    /// aggregate id, exact operation key, exact fare.
    /// </summary>
    public async Task<string> PaymentAuthorizedAsync(WebApplicationFactory<TripSvc::Program> host,
        Guid tripId, long amountMinor, string currency)
    {
        var messageId = Guid.NewGuid();
        var operationId = Guid.NewGuid();
        var operationKey = $"trip:{tripId:N}:authorize:v1";
        var payload = JsonSerializer.SerializeToElement(new
        {
            messageId,
            messageType = "PaymentAuthorized",
            schemaVersion = 1,
            tripId,
            operationId,
            operationKey,
            paymentStatus = "AUTHORIZED",
            amountMinor,
            currency,
            occurredAt = DateTimeOffset.UtcNow
        }, new JsonSerializerOptions(JsonSerializerDefaults.Web));
        var envelope = new MessageEnvelopeV1<JsonElement>(messageId, "PaymentAuthorized", 1,
            DateTimeOffset.UtcNow, "rescue-e2e", "rescue-e2e", operationId.ToString("D"), null, payload);
        using var scope = host.Services.CreateScope();
        var handler = scope.ServiceProvider.GetRequiredService<TripMessageHandler>();
        await handler.HandleAsync(envelope, default);
        return operationKey;
    }

    private async Task<string> CreateDatabaseAsync(string adminConnection, string prefix)
    {
        var name = prefix + "_" + Guid.NewGuid().ToString("N");
        await using var connection = new NpgsqlConnection(adminConnection);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand($"CREATE DATABASE \"{name}\"", connection);
        await command.ExecuteNonQueryAsync();
        return new NpgsqlConnectionStringBuilder(adminConnection) { Database = name }.ConnectionString;
    }

    private static string Resolve(string connectionString)
    {
        var host = Environment.GetEnvironmentVariable("POSTGRES_TEST_HOST");
        return string.IsNullOrWhiteSpace(host)
            ? connectionString
            : new NpgsqlConnectionStringBuilder(connectionString) { Host = host }.ConnectionString;
    }

    private static DbContextOptions<T> Options<T>(string connectionString) where T : DbContext =>
        new DbContextOptionsBuilder<T>().UseNpgsql(connectionString).Options;

    public async Task DisposeAsync()
    {
        Matching?.Dispose();
        matchingHost?.Dispose();
        UnreachableTrip?.Dispose();
        unreachableHost?.Dispose();
        Driver?.Dispose();
        driverHost?.Dispose();
        Trip?.Dispose();
        tripHost?.Dispose();
        if (broker is not null) await broker.DisposeAsync();
        await Redis.DisposeAsync();
        await postgres.DisposeAsync();
    }
}

/// <summary>
/// One rescue cycle, observed through the production hosts. Built lazily once
/// per fixture so each test can name a single property without re-running the
/// whole workflow, and each test stays independent of execution order.
/// </summary>
public sealed record RescueScenario(
    string RiderId,
    string RiderToken,
    Guid TripId,
    long FareMinor,
    string Currency,
    string DriverAId,
    string DriverAToken,
    Guid ReservationA,
    Guid OldChallengeId,
    string OldPin,
    JsonElement RecoveringSnapshot,
    string PaymentOperationKey,
    string DriverBId,
    string DriverBToken,
    Guid ReservationB,
    JsonElement ReplacementSnapshot);

public sealed record AcceptedReplacement(RescueScenario Scenario, JsonElement DriverState,
    HttpStatusCode AcceptStatus, string AcceptBody, JsonElement AcceptedTrip);

public sealed partial class RescueReplacementProductionFixture
{
    private const double Lat = 10.7712;
    private const double Lon = 106.6981;

    private readonly Lazy<Task<RescueScenario>> scenario;
    private readonly Lazy<Task<AcceptedReplacement>> acceptedReplacement;

    public RescueReplacementProductionFixture()
    {
        scenario = new(BuildScenarioCoreAsync, LazyThreadSafetyMode.ExecutionAndPublication);
        acceptedReplacement = new(AcceptReplacementCoreAsync, LazyThreadSafetyMode.ExecutionAndPublication);
    }

    public Task<RescueScenario> ScenarioAsync() => scenario.Value;

    /// <summary>
    /// A second, independent rescue cycle carried one step further: the
    /// replacement Driver accepts through the existing Driver command. Kept
    /// separate so the read-only properties of the first cycle are never
    /// disturbed by this mutation, whatever order the tests run in.
    /// </summary>
    public Task<AcceptedReplacement> AcceptedReplacementAsync() => acceptedReplacement.Value;

    private async Task<AcceptedReplacement> AcceptReplacementCoreAsync()
    {
        var cycle = await BuildScenarioCoreAsync();
        using var stateResponse = await Send(Driver, HttpMethod.Get, "/driver/state", null, cycle.DriverBToken);
        var driverState = await JsonAsync(stateResponse);
        using var accepted = await Send(Driver, HttpMethod.Post, $"/driver/trips/{cycle.TripId}/accept", new
        {
            operationId = Guid.NewGuid(), reservationId = cycle.ReservationB, matchingRound = 1,
            expectedVersion = driverState.GetProperty("version").GetInt32(),
            correlationId = cycle.TripId.ToString("D")
        }, cycle.DriverBToken);
        var acceptStatus = accepted.StatusCode;
        // An authorized Trip advances straight through DRIVER_ACCEPTED to
        // READY_TO_START in the same write (authorize-before-accept ordering).
        var acceptedTrip = await WaitForTripRoundAsync(Trip, cycle.TripId, 1, "READY_TO_START", cycle.RiderToken);
        return new AcceptedReplacement(cycle, driverState, acceptStatus,
            await accepted.Content.ReadAsStringAsync(), acceptedTrip);
    }

    private async Task<RescueScenario> BuildScenarioCoreAsync()
    {
        var driverA = await OnlineDriverAsync(Lat, Lon);
        var riderId = "rescue-rider-" + Guid.NewGuid().ToString("N");
        var riderToken = Token(riderId, "Rider");
        using var created = await Send(Trip, HttpMethod.Post, "/rides", new
        {
            pickup = new { latitude = Lat, longitude = Lon },
            dropoff = new { latitude = Lat + 0.01, longitude = Lon + 0.01 }
        }, riderToken, "create-" + Guid.NewGuid().ToString("N"));
        if (created.StatusCode != HttpStatusCode.Created)
            throw new Xunit.Sdk.XunitException(
                $"CreateRide failed: {created.StatusCode} {await created.Content.ReadAsStringAsync()}");
        var createdBody = await JsonAsync(created);
        var tripId = createdBody.GetProperty("tripId").GetGuid();
        var fareMinor = createdBody.GetProperty("fare").GetProperty("amountMinor").GetInt64();
        var currency = createdBody.GetProperty("fare").GetProperty("currency").GetString()!;

        var reserved = await WaitForTripAsync(Trip, tripId, "DRIVER_RESERVED", riderToken);
        if (reserved.GetProperty("assignedDriverId").GetString() != driverA.DriverId)
            throw new Xunit.Sdk.XunitException(
                $"Round 0 was not assigned to the online driver: {reserved}");
        var reservationA = reserved.GetProperty("reservationId").GetGuid();

        using var stateResponse = await Send(Driver, HttpMethod.Get, "/driver/state", null, driverA.Token);
        var driverState = await JsonAsync(stateResponse);
        var driverVersion = driverState.GetProperty("version").GetInt32();
        using var accepted = await Send(Driver, HttpMethod.Post, $"/driver/trips/{tripId}/accept", new
        {
            operationId = Guid.NewGuid(), reservationId = reservationA, matchingRound = 0,
            expectedVersion = driverVersion, correlationId = tripId.ToString("D")
        }, driverA.Token);
        if (accepted.StatusCode != HttpStatusCode.OK)
            throw new Xunit.Sdk.XunitException(
                $"Driver A accept failed: {accepted.StatusCode} {await accepted.Content.ReadAsStringAsync()}");
        var acceptedTrip = await WaitForTripAsync(Trip, tripId, "DRIVER_ACCEPTED", riderToken);

        using var pinResponse = await Send(Trip, HttpMethod.Get,
            $"/rides/{tripId}/pickup-challenge", null, riderToken);
        if (pinResponse.StatusCode != HttpStatusCode.OK)
            throw new Xunit.Sdk.XunitException($"Pickup challenge read failed: {pinResponse.StatusCode}");
        var pinBody = await JsonAsync(pinResponse);
        var oldChallengeId = pinBody.GetProperty("challengeId").GetGuid();
        var oldPin = pinBody.GetProperty("pin").GetString()!;

        var paymentOperationKey = await PaymentAuthorizedAsync(
            tripHost, tripId, fareMinor, currency);
        for (var attempt = 0; attempt < 120; attempt++)
        {
            using var read = await Send(Trip, HttpMethod.Get, $"/rides/{tripId}", null, riderToken);
            if (read.IsSuccessStatusCode && (await JsonAsync(read))
                .GetProperty("isPaymentAuthorized").GetBoolean()) break;
            await Task.Delay(100);
        }
        using var authorized = await Send(Trip, HttpMethod.Get, $"/rides/{tripId}", null, riderToken);
        var authorizedBody = await JsonAsync(authorized);
        var rescueVersion = authorizedBody.GetProperty("statusVersion").GetInt64();

        using var rescued = await Send(Trip, HttpMethod.Post, $"/rides/{tripId}/unable-to-pickup", new
        {
            expectedVersion = rescueVersion, reservationId = reservationA, matchingRound = 0
        }, driverA.Token);
        if (rescued.StatusCode != HttpStatusCode.OK)
            throw new Xunit.Sdk.XunitException(
                $"Rescue failed: {rescued.StatusCode} {await rescued.Content.ReadAsStringAsync()}");
        var recovering = await JsonAsync(rescued);

        var driverB = await OnlineDriverAsync(Lat + 0.0004, Lon + 0.0004);
        await WaitForTripRoundAsync(Trip, tripId, 1, "MATCHING", riderToken);
        var replacement = await WaitForTripRoundAsync(Trip, tripId, 1, "DRIVER_RESERVED", riderToken);
        if (replacement.GetProperty("assignedDriverId").GetString() != driverB.DriverId)
            throw new Xunit.Sdk.XunitException(
                $"Replacement round was not assigned to the new online driver: {replacement}");

        return new RescueScenario(riderId, riderToken, tripId, fareMinor, currency,
            driverA.DriverId, driverA.Token, reservationA, oldChallengeId, oldPin,
            recovering, paymentOperationKey, driverB.DriverId, driverB.Token,
            replacement.GetProperty("reservationId").GetGuid(), replacement);
    }
}

public sealed class RescueReplacementProductionTests(RescueReplacementProductionFixture fixture)
    : IClassFixture<RescueReplacementProductionFixture>
{
    // Proof 1 + 10: the authorized current Driver rescues a legal pre-start
    // assignment; the same Trip keeps its frozen fare and moves to RECOVERING.
    [Fact]
    public async Task Authorized_current_driver_rescue_keeps_one_trip_and_fare_in_recovering()
    {
        var scenario = await fixture.ScenarioAsync();
        var recovering = scenario.RecoveringSnapshot;
        Assert.Equal(scenario.TripId, recovering.GetProperty("tripId").GetGuid());
        Assert.Equal("RECOVERING", recovering.GetProperty("state").GetString());
        Assert.Equal(0, recovering.GetProperty("matchingRound").GetInt32());
        Assert.Equal(scenario.DriverAId, recovering.GetProperty("assignedDriverId").GetString());
        Assert.Equal(scenario.ReservationA, recovering.GetProperty("reservationId").GetGuid());
        Assert.Equal(scenario.FareMinor, recovering.GetProperty("fare").GetProperty("amountMinor").GetInt64());
        Assert.Equal(scenario.Currency, recovering.GetProperty("fare").GetProperty("currency").GetString());
        // ...and the replacement round keeps that same frozen fare.
        Assert.Equal(scenario.FareMinor,
            scenario.ReplacementSnapshot.GetProperty("fare").GetProperty("amountMinor").GetInt64());
        Assert.Equal(scenario.Currency,
            scenario.ReplacementSnapshot.GetProperty("fare").GetProperty("currency").GetString());
    }

    // Proof 2: a superseded or unauthorized Driver cannot request a rescue.
    [Fact]
    public async Task Superseded_and_foreign_drivers_cannot_request_rescue()
    {
        var scenario = await fixture.ScenarioAsync();
        using var beforeResponse = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Get, $"/rides/{scenario.TripId}", null, scenario.RiderToken);
        var before = await RescueReplacementProductionFixture.JsonAsync(beforeResponse);
        var currentVersion = before.GetProperty("statusVersion").GetInt64();

        // The old assignment is superseded: its reservation/round no longer
        // identifies the current assignment of the same Trip.
        using var superseded = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/rides/{scenario.TripId}/unable-to-pickup", new
            {
                expectedVersion = currentVersion,
                reservationId = scenario.ReservationA,
                matchingRound = 0
            }, scenario.DriverAToken);
        Assert.Equal(HttpStatusCode.Conflict, superseded.StatusCode);

        // A Driver that never owned this Trip is rejected on identity alone.
        var foreignToken = fixture.Token("foreign-driver-" + Guid.NewGuid().ToString("N"), "Driver");
        using var foreign = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/rides/{scenario.TripId}/unable-to-pickup", new
            {
                expectedVersion = currentVersion,
                reservationId = scenario.ReservationB,
                matchingRound = 1
            }, foreignToken);
        Assert.Equal(HttpStatusCode.Conflict, foreign.StatusCode);

        // Neither rejected command mutated the Trip: the current assignment is
        // still the replacement one at the same revision.
        using var read = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Get, $"/rides/{scenario.TripId}", null, scenario.RiderToken);
        var body = await RescueReplacementProductionFixture.JsonAsync(read);
        Assert.Equal(before.GetProperty("state").GetString(), body.GetProperty("state").GetString());
        Assert.Equal(currentVersion, body.GetProperty("statusVersion").GetInt64());
        Assert.Equal(1, body.GetProperty("matchingRound").GetInt32());
        Assert.Equal(scenario.DriverBId, body.GetProperty("assignedDriverId").GetString());
        Assert.Equal(scenario.ReservationB, body.GetProperty("reservationId").GetGuid());
    }

    // Proof 3 + 4: the old pickup context is revoked and the old Driver has no
    // command authority left — neither the old PIN verifies nor StartTrip runs.
    [Fact]
    public async Task Old_pickup_pin_and_old_driver_commands_are_dead_after_rescue()
    {
        var scenario = await fixture.ScenarioAsync();

        using var verify = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/driver/rides/{scenario.TripId}/pickup/verify", new
            {
                challengeId = scenario.OldChallengeId, pin = scenario.OldPin
            }, scenario.DriverAToken);
        Assert.NotEqual(HttpStatusCode.OK, verify.StatusCode);
        Assert.Contains(verify.StatusCode,
            new[] { HttpStatusCode.Conflict, HttpStatusCode.Gone, HttpStatusCode.Forbidden });
        // ...and the original PIN cannot be verified by the NEW assignment
        // either: the challenge itself is dead, not merely out of the old
        // Driver's authority.
        using var foreignVerify = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/driver/rides/{scenario.TripId}/pickup/verify", new
            {
                challengeId = scenario.OldChallengeId, pin = scenario.OldPin
            }, scenario.DriverBToken);
        Assert.NotEqual(HttpStatusCode.OK, foreignVerify.StatusCode);
        Assert.Contains(foreignVerify.StatusCode,
            new[] { HttpStatusCode.Conflict, HttpStatusCode.Gone, HttpStatusCode.Forbidden });

        // The Rider's current challenge is the replacement one, never the old
        // revoked row.
        using var pin = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Get, $"/rides/{scenario.TripId}/pickup-challenge", null, scenario.RiderToken);
        var pinBody = await RescueReplacementProductionFixture.JsonAsync(pin);
        Assert.Equal(HttpStatusCode.OK, pin.StatusCode);
        Assert.NotEqual(scenario.OldChallengeId, pinBody.GetProperty("challengeId").GetGuid());

        // StartTrip for the superseded (reservation, round) is rejected: the
        // Driver's own authority no longer carries that assignment.
        using var start = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/driver/rides/{scenario.TripId}/start", new
            {
                operationId = Guid.NewGuid(), reservationId = scenario.ReservationA, matchingRound = 0,
                expectedVersion = scenario.RecoveringSnapshot.GetProperty("statusVersion").GetInt64()
            }, scenario.DriverAToken);
        Assert.NotEqual(HttpStatusCode.OK, start.StatusCode);
        Assert.Contains(start.StatusCode,
            new[] { HttpStatusCode.Conflict, HttpStatusCode.NotFound, HttpStatusCode.PreconditionFailed });
    }

    // Proof 5: while the exact release is UNKNOWN the Trip stays RECOVERING,
    // stages no replacement admission and publishes no new round. The Driver
    // authority is genuinely unreachable, so the outcome is an honest UNKNOWN.
    [Fact]
    public async Task Unresolved_exact_release_keeps_recovering_and_opens_no_round()
    {
        var riderId = "rescue-unknown-rider-" + Guid.NewGuid().ToString("N");
        var riderToken = fixture.Token(riderId, "Rider");
        using var created = await RescueReplacementProductionFixture.Send(fixture.UnreachableTrip,
            HttpMethod.Post, "/rides", new
            {
                pickup = new { latitude = 10.78, longitude = 106.70 },
                dropoff = new { latitude = 10.79, longitude = 106.71 }
            }, riderToken, "create-" + Guid.NewGuid().ToString("N"));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = (await RescueReplacementProductionFixture.JsonAsync(created))
            .GetProperty("tripId").GetGuid();

        // Assignment facts arrive through the production consumer; this host
        // runs without a broker, so they are delivered directly.
        var driverId = "rescue-unknown-driver-" + Guid.NewGuid().ToString("N")[..12];
        var reservationId = Guid.NewGuid();
        await DeliverDriverFactAsync(fixture, tripId, driverId, reservationId, "DriverReserved", 1);
        await DeliverDriverFactAsync(fixture, tripId, driverId, reservationId, "DriverAccepted", 2);

        using var assigned = await RescueReplacementProductionFixture.Send(fixture.UnreachableTrip,
            HttpMethod.Get, $"/rides/{tripId}", null, riderToken);
        var assignedBody = await RescueReplacementProductionFixture.JsonAsync(assigned);
        Assert.Equal("DRIVER_ACCEPTED", assignedBody.GetProperty("state").GetString());

        using var rescued = await RescueReplacementProductionFixture.Send(fixture.UnreachableTrip,
            HttpMethod.Post, $"/rides/{tripId}/unable-to-pickup", new
            {
                expectedVersion = assignedBody.GetProperty("statusVersion").GetInt64(),
                reservationId,
                matchingRound = 0
            }, fixture.Token(driverId, "Driver"));
        Assert.Equal(HttpStatusCode.OK, rescued.StatusCode);
        Assert.Equal("RECOVERING",
            (await RescueReplacementProductionFixture.JsonAsync(rescued)).GetProperty("state").GetString());

        // Give the cleanup executor several poll cycles to try the release.
        await using var db = new TripDbContext(fixture.IsolatedTripOptions());
        var attempted = false;
        for (var attempt = 0; attempt < 60; attempt++)
        {
            await Task.Delay(500);
            var intent = await db.CleanupIntents.AsNoTracking().SingleOrDefaultAsync(x =>
                x.TripId == tripId && x.Kind == "ReleaseReservation");
            if (intent is { AttemptCount: > 0 })
            {
                attempted = true;
                Assert.Null(intent.ConfirmedAt);
                break;
            }
        }
        Assert.True(attempted, "The cleanup executor never attempted the exact release obligation.");

        var trip = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        Assert.Equal("RECOVERING", trip.State);
        Assert.Equal(0, trip.MatchingRound);
        Assert.Equal(driverId, trip.AssignedDriverId);
        Assert.Equal(reservationId, trip.ReservationId);
        Assert.False(await db.ReplacementAdmissions.AsNoTracking().AnyAsync(x => x.TripId == tripId));
        var outbox = await db.Outbox.AsNoTracking()
            .Where(x => x.AggregateId == tripId).ToListAsync();
        Assert.DoesNotContain(outbox, x => x.MessageType == "RideRequested" &&
            x.Headers.Contains("matching.ride-requested"));
    }

    // Proof 6 + 7 + 12: conclusive release opens exactly one new round which
    // assigns a new Driver, while the superseded Driver is fully released and
    // the Trip keeps one current assignment.
    [Fact]
    public async Task Conclusive_release_opens_one_replacement_round_and_releases_the_old_driver()
    {
        var scenario = await fixture.ScenarioAsync();
        Assert.Equal(1, scenario.ReplacementSnapshot.GetProperty("matchingRound").GetInt32());
        Assert.NotEqual(scenario.DriverAId, scenario.DriverBId);
        Assert.NotEqual(scenario.ReservationA, scenario.ReservationB);

        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var rounds = await matching.MatchingRounds.AsNoTracking()
            .Where(x => x.TripId == scenario.TripId).OrderBy(x => x.MatchingRound).ToListAsync();
        Assert.Equal(2, rounds.Count);
        Assert.Equal(0, rounds[0].MatchingRound);
        Assert.Equal(scenario.ReservationA, rounds[0].WinningReservationId);
        Assert.Equal(1, rounds[1].MatchingRound);
        Assert.Equal(scenario.ReservationB, rounds[1].WinningReservationId);
        // Exactly one attempt per round won a reservation: the old lineage is
        // kept for evidence, never re-used for the replacement assignment.
        var attempts = await matching.MatchingAttempts.AsNoTracking()
            .Where(x => x.TripId == scenario.TripId).ToListAsync();
        Assert.Single(attempts, x => x.MatchingRound == 0 && x.ReservationId == scenario.ReservationA);
        Assert.Single(attempts, x => x.MatchingRound == 1 && x.ReservationId == scenario.ReservationB);

        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var oldDriver = await driver.Drivers.AsNoTracking().SingleAsync(x => x.DriverId == scenario.DriverAId);
        Assert.Equal(DriverRowStatuses.Available, oldDriver.Status);
        Assert.Null(oldDriver.ReservationId);
        Assert.Null(oldDriver.ReservedTripId);
        var oldHistory = await driver.ReservationHistory.AsNoTracking()
            .SingleAsync(x => x.ReservationId == scenario.ReservationA);
        Assert.NotNull(oldHistory.ReleasedAt);
        var newDriver = await driver.Drivers.AsNoTracking().SingleAsync(x => x.DriverId == scenario.DriverBId);
        Assert.Equal(DriverRowStatuses.Reserved, newDriver.Status);
        Assert.Equal(scenario.ReservationB, newDriver.ReservationId);
        Assert.Equal(scenario.TripId, newDriver.ReservedTripId);

        await using var trip = new TripDbContext(fixture.TripOptions);
        var row = await trip.Trips.AsNoTracking().SingleAsync(x => x.TripId == scenario.TripId);
        Assert.Equal(scenario.DriverBId, row.AssignedDriverId);
        Assert.Equal(scenario.ReservationB, row.ReservationId);
        Assert.Equal(1, row.MatchingRound);
        Assert.Equal(1, row.RescueCount);
        // One durable admission. It was live for the precheck and is revoked
        // with the exact reason as soon as the replacement reservation exists
        // (the admission authorises one round-opening, never a live grant).
        var admission = await trip.ReplacementAdmissions.AsNoTracking()
            .SingleAsync(x => x.TripId == scenario.TripId);
        Assert.Equal(0, admission.SupersededMatchingRound);
        Assert.Equal(1, admission.NewMatchingRound);
        Assert.Equal(scenario.ReservationA, admission.ReservationId);
        Assert.Equal(scenario.DriverAId, admission.DriverId);
        Assert.Equal("replacement-reserved", admission.RevokedReason);
        Assert.NotNull(admission.RevokedAt);
        var release = await trip.CleanupIntents.AsNoTracking().SingleAsync(x =>
            x.TripId == scenario.TripId && x.Kind == "ReleaseReservation" &&
            x.Identity == scenario.ReservationA.ToString("D"));
        Assert.NotNull(release.ConfirmedAt);
    }

    // Proof 8 + 9 + 13: the replacement accepts through the existing Driver
    // command path, the new pickup context belongs to that assignment, and the
    // canonical single rescue cycle is already spent.
    [Fact]
    public async Task Replacement_accepts_and_the_second_rescue_cycle_is_rejected()
    {
        // Its own rescue cycle: this test mutates the Trip, so it must not share
        // one with the read-only properties above.
        var accepted = await fixture.AcceptedReplacementAsync();
        var scenario = accepted.Scenario;
        Assert.Equal(HttpStatusCode.OK, accepted.AcceptStatus);
        var driverState = accepted.DriverState;
        Assert.Equal("RESERVED", driverState.GetProperty("status").GetString());
        Assert.Equal(scenario.ReservationB, driverState.GetProperty("currentReservationId").GetGuid());
        Assert.Equal(scenario.TripId, driverState.GetProperty("currentTripId").GetGuid());

        var acceptedTrip = accepted.AcceptedTrip;
        Assert.Equal("READY_TO_START", acceptedTrip.GetProperty("state").GetString());
        Assert.Equal(scenario.DriverBId, acceptedTrip.GetProperty("assignedDriverId").GetString());
        Assert.Equal(scenario.ReservationB, acceptedTrip.GetProperty("reservationId").GetGuid());
        Assert.True(acceptedTrip.GetProperty("isPaymentAuthorized").GetBoolean());

        // Proof 9: the current pickup context belongs to the new assignment and
        // the old challenge stays dead.
        using var pin = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Get, $"/rides/{scenario.TripId}/pickup-challenge", null, scenario.RiderToken);
        Assert.Equal(HttpStatusCode.OK, pin.StatusCode);
        var newChallengeId = (await RescueReplacementProductionFixture.JsonAsync(pin))
            .GetProperty("challengeId").GetGuid();
        Assert.NotEqual(scenario.OldChallengeId, newChallengeId);
        await using (var trip = new TripDbContext(fixture.TripOptions))
        {
            var newChallenge = await trip.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == newChallengeId);
            Assert.Equal(scenario.TripId, newChallenge.TripId);
            Assert.Equal(1, newChallenge.MatchingRound);
            Assert.Equal(scenario.ReservationB, newChallenge.ReservationId);
            var oldChallenge = await trip.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == scenario.OldChallengeId);
            Assert.Equal(TripPickupChallenge.Revoked, oldChallenge.State);

            // The replacement round inherits the SAME Trip-level payment
            // identity: accepting it issues no second authorization effect.
            var sagas = await trip.Sagas.AsNoTracking()
                .Where(x => x.TripId == scenario.TripId).OrderBy(x => x.MatchingRound).ToListAsync();
            Assert.Equal(2, sagas.Count);
            Assert.All(sagas, saga => Assert.Equal(scenario.PaymentOperationKey, saga.AuthorizationKey));
            Assert.All(sagas, saga => Assert.True(saga.AuthorizationResolved && saga.AuthorizationSucceeded));
            Assert.All(sagas, saga => Assert.Null(saga.VoidKey));
            Assert.Single(await trip.Outbox.AsNoTracking()
                .Where(x => x.AggregateId == scenario.TripId &&
                    x.MessageType == "AuthorizePayment").ToListAsync());
        }

        // Proof 13: the Trip already used its single canonical rescue cycle.
        using var second = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Post, $"/rides/{scenario.TripId}/unable-to-pickup", new
            {
                expectedVersion = acceptedTrip.GetProperty("statusVersion").GetInt64(),
                reservationId = scenario.ReservationB,
                matchingRound = 1
            }, scenario.DriverBToken);
        Assert.Equal(HttpStatusCode.Conflict, second.StatusCode);
        Assert.Equal("RESCUE_LIMIT_REACHED",
            (await RescueReplacementProductionFixture.JsonAsync(second)).GetProperty("code").GetString());

        // The rejected cycle changed nothing.
        using var after = await RescueReplacementProductionFixture.Send(fixture.Trip,
            HttpMethod.Get, $"/rides/{scenario.TripId}", null, scenario.RiderToken);
        var afterBody = await RescueReplacementProductionFixture.JsonAsync(after);
        Assert.Equal("READY_TO_START", afterBody.GetProperty("state").GetString());
        Assert.Equal(acceptedTrip.GetProperty("statusVersion").GetInt64(),
            afterBody.GetProperty("statusVersion").GetInt64());
        Assert.Equal(scenario.ReservationB, afterBody.GetProperty("reservationId").GetGuid());
        Assert.Equal(1, afterBody.GetProperty("matchingRound").GetInt32());
    }


    // Proof 11: the rescue never creates a second payment authorization effect.
    [Fact]
    public async Task Rescue_reuses_one_payment_authorization_effect()
    {
        var scenario = await fixture.ScenarioAsync();
        await using var trip = new TripDbContext(fixture.TripOptions);

        // Exactly one authorize command was ever staged for this Trip, and no
        // compensating money effect was issued by the rescue.
        var outbox = await trip.Outbox.AsNoTracking()
            .Where(x => x.AggregateId == scenario.TripId).ToListAsync();
        Assert.Single(outbox, x => x.MessageType == "AuthorizePayment");
        Assert.DoesNotContain(outbox, x => x.MessageType is "VoidPayment" or "CapturePayment");

        // The superseded round's workflow retains the one Trip-level payment
        // identity: the rescue concludes it without a second authorization.
        var sagas = await trip.Sagas.AsNoTracking()
            .Where(x => x.TripId == scenario.TripId).OrderBy(x => x.MatchingRound).ToListAsync();
        var superseded = Assert.Single(sagas);
        Assert.Equal(0, superseded.MatchingRound);
        Assert.Equal(scenario.PaymentOperationKey, superseded.AuthorizationKey);
        Assert.True(superseded.AuthorizationResolved && superseded.AuthorizationSucceeded);
        Assert.Equal("RESCUED", superseded.CurrentStep);
        Assert.Equal("SUCCEEDED", superseded.Status);
        Assert.Null(superseded.VoidKey);
        Assert.Null(superseded.CaptureKey);
    }

    private static async Task DeliverDriverFactAsync(RescueReplacementProductionFixture fixture,
        Guid tripId, string driverId, Guid reservationId, string type, long version)
    {
        var payload = JsonSerializer.SerializeToElement(
            new TripIntegrationFact(tripId, 0, driverId, reservationId,
                OperationId: type == "DriverAccepted" ? Guid.NewGuid() : null),
            new JsonSerializerOptions(JsonSerializerDefaults.Web));
        var envelope = new MessageEnvelopeV1<JsonElement>(Guid.NewGuid(), type, 1,
            DateTimeOffset.UtcNow, "rescue-unknown", "rescue-unknown", driverId, version, payload);
        using var scope = fixture.IsolatedHost.Services.CreateScope();
        await scope.ServiceProvider.GetRequiredService<TripMessageHandler>()
            .HandleAsync(envelope, default);
    }
}
