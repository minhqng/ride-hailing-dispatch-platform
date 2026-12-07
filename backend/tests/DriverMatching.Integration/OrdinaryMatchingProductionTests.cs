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
using DriverSvc::Driver.Messaging;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using RabbitMQ.Client;
using RabbitMQ.Client.Events;
using RideHailing.Messaging;
using StackExchange.Redis;
using Testcontainers.PostgreSql;
using TripSvc::Trip.Infrastructure.Persistence;

namespace DriverMatching.Integration;

/// <summary>
/// One real, end-to-end ordinary ride admission: Rider CreateRide, Trip
/// outbox, Matching intake and executor, authenticated Trip permission,
/// guarded Driver reservation, durable Trip assignment and Driver acceptance.
/// Also proves the no-driver terminal path through the production Matching
/// outbox relay. Real PostgreSQL, Redis, RabbitMQ and Kestrel hosts.
/// </summary>
public sealed class OrdinaryMatchingProductionFixture : IAsyncLifetime
{
    private const string Issuer = "ordinary-e2e-issuer";
    private const string Audience = "ordinary-e2e-api";
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private IContainer broker = null!;
    private readonly string brokerPassword = Guid.NewGuid().ToString("N");
    private WebApplicationFactory<TripSvc::Program> tripHost = null!;
    private WebApplicationFactory<DriverSvc::Program> driverHost = null!;
    private WebApplicationFactory<MatchingSvc::Program> matchingHost = null!;
    public SharedRedisHost Redis { get; } = new();
    public HttpClient Trip { get; private set; } = null!;
    public HttpClient Driver { get; private set; } = null!;
    public HttpClient Matching { get; private set; } = null!;
    public string Key { get; } = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    public DbContextOptions<TripDbContext> TripOptions { get; private set; } = null!;
    public DbContextOptions<DriverDbContext> DriverOptions { get; private set; } = null!;
    public DbContextOptions<MatchingDbContext> MatchingOptions { get; private set; } = null!;
    private string tripConnection = "", driverConnection = "", matchingConnection = "";

    public async Task InitializeAsync()
    {
        await postgres.StartAsync();
        var admin = Resolve(postgres.GetConnectionString());
        tripConnection = await CreateDatabaseAsync(admin, "ordinary_trip");
        driverConnection = await CreateDatabaseAsync(admin, "ordinary_driver");
        matchingConnection = await CreateDatabaseAsync(admin, "ordinary_matching");
        TripOptions = Options<TripDbContext>(tripConnection);
        DriverOptions = Options<DriverDbContext>(driverConnection);
        MatchingOptions = Options<MatchingDbContext>(matchingConnection);
        await Redis.InitializeAsync();

        broker = new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", "ordinary_e2e")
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
            ["Messaging:Username"] = "ordinary_e2e",
            ["Messaging:Password"] = brokerPassword,
            ["Messaging:Tls"] = "false",
        };
        tripHost = CreateTripHost(common);
        Trip = Start(tripHost);
        await WaitReadyAsync(Trip, "trip");

        driverHost = CreateDriverHost(common);
        Driver = Start(driverHost);
        await WaitReadyAsync(Driver, "driver");

        var matchingSettings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:MatchingDatabase"] = matchingConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Matching:Ordinary:Enabled"] = "true",
            ["Matching:Ordinary:PollMilliseconds"] = "250",
            ["Matching:Ordinary:BatchSize"] = "20",
            ["Matching:Ordinary:MaxStartsPerPass"] = "20",
            ["Matching:Ordinary:PassBudgetSeconds"] = "30",
            ["CandidateStartAuthority:BaseUrl"] = Trip.BaseAddress!.ToString(),
            ["CandidateStartAuthority:BearerToken"] = Token("matching-service", "MatchingService"),
            ["DriverReservationAuthority:BaseUrl"] = Driver.BaseAddress!.ToString(),
            ["DriverReservationAuthority:BearerToken"] = Token("matching-service", "MatchingService"),
        };
        matchingHost = CreateMatchingHost(matchingSettings);
        Matching = Start(matchingHost);
        await WaitReadyAsync(Matching, "matching");
    }

    private string BrokerHost => Environment.GetEnvironmentVariable("RABBIT_TEST_HOST") ?? broker.Hostname;
    private int BrokerPort => broker.GetMappedPublicPort(5672);

    private WebApplicationFactory<TripSvc::Program> CreateTripHost(Dictionary<string, string?> common)
    {
        var settings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:TripDatabase"] = tripConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Messaging:Enabled"] = "true",
            ["Cleanup:Enabled"] = "false",
            ["DriverRuntime:RecoveryEnabled"] = "false",
            ["ReplacementTransport:Enabled"] = "false",
            ["MatchingAdmission:Enabled"] = "true",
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

    private async Task DeclareTopologyAsync()
    {
        var factory = new RabbitMQ.Client.ConnectionFactory
        {
            HostName = BrokerHost, Port = BrokerPort, VirtualHost = "/",
            UserName = "ordinary_e2e", Password = brokerPassword, AutomaticRecoveryEnabled = false
        };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
    }

    public async Task<(string DriverId, string Session, string Token)> OnlineDriverAsync(double lat, double lon)
    {
        var driverId = "ordinary-driver-" + Guid.NewGuid().ToString("N");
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
        {
            // Production Identity always emits driverApproved; the Driver host's
            // approval gate fails closed without it (DriverAuthResultHandler).
            claims.Add(new Claim("driverApproved", "true"));
        }
        if (session is not null)
        {
            claims.Add(new("driver_session_epoch", epoch.ToString()));
            claims.Add(new("driver_session_id", session));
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

    private static async Task WaitReadyAsync(HttpClient client, string name)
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

    private RabbitMQ.Client.ConnectionFactory BrokerFactory() => new()
    {
        HostName = BrokerHost,
        Port = BrokerPort,
        VirtualHost = "/",
        UserName = "ordinary_e2e",
        Password = brokerPassword,
        AutomaticRecoveryEnabled = false
    };

    /// <summary>Captures the exact Trip outbox body for the next RideRequested publish.</summary>
    public async Task<(byte[] Body, string MessageId)> CaptureNextRideRequestedAsync(TimeSpan timeout)
    {
        await using var connection = await BrokerFactory().CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        var queue = await channel.QueueDeclareAsync(queue: string.Empty, durable: false, exclusive: true, autoDelete: true);
        await channel.QueueBindAsync(queue.QueueName, RabbitTopologyV1.CommandsExchange, "ride.requested");
        var received = new TaskCompletionSource<(byte[], string)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var consumer = new AsyncEventingBasicConsumer(channel);
        consumer.ReceivedAsync += (_, delivery) =>
        {
            received.TrySetResult((delivery.Body.ToArray(), delivery.BasicProperties.MessageId!));
            return Task.CompletedTask;
        };
        await channel.BasicConsumeAsync(queue.QueueName, autoAck: true, consumer: consumer);
        return await received.Task.WaitAsync(timeout);
    }

    /// <summary>Republishes the exact committed message identity and body.</summary>
    public async Task RepublishRideRequestedAsync(byte[] body, string messageId)
    {
        await using var connection = await BrokerFactory().CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        var properties = new BasicProperties
        {
            Persistent = true,
            ContentType = "application/json",
            MessageId = messageId,
            Type = "RideRequested",
            CorrelationId = "w14-replay"
        };
        await channel.BasicPublishAsync(RabbitTopologyV1.CommandsExchange, "ride.requested",
            mandatory: true, basicProperties: properties, body: body);
    }

    public async Task<BrokerQueueStats> IntakeStatsAsync()
    {
        using var client = new HttpClient();
        var credentials = Convert.ToBase64String(
            System.Text.Encoding.UTF8.GetBytes($"ordinary_e2e:{brokerPassword}"));
        client.DefaultRequestHeaders.Authorization =
            new System.Net.Http.Headers.AuthenticationHeaderValue("Basic", credentials);
        var address = $"http://{broker.Hostname}:{broker.GetMappedPublicPort(15672)}/api/queues/%2F/matching.intake.v1";
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                using var document = JsonDocument.Parse(await client.GetStringAsync(address));
                var root = document.RootElement;
                var stats = root.TryGetProperty("message_stats", out var value) ? value : default;
                long Read(string name) => stats.ValueKind == JsonValueKind.Object &&
                    stats.TryGetProperty(name, out var item) ? item.GetInt64() : 0;
                return new BrokerQueueStats(Read("deliver_get"), Read("ack"), Read("redeliver_get"),
                    root.GetProperty("messages").GetInt32(), root.GetProperty("consumers").GetInt32(),
                    root.GetProperty("type").GetString() ?? string.Empty);
            }
            catch (Exception) when (attempt < 20) { await Task.Delay(250); }
        }
    }

    public async Task DisposeAsync()
    {
        Matching?.Dispose();
        matchingHost?.Dispose();
        Driver?.Dispose();
        driverHost?.Dispose();
        Trip?.Dispose();
        tripHost?.Dispose();
        if (broker is not null) await broker.DisposeAsync();
        await Redis.DisposeAsync();
        await postgres.DisposeAsync();
    }
}

public sealed record BrokerQueueStats(long Delivered, long Acked, long Redelivered, int Messages, int Consumers, string Type);

public sealed class OrdinaryMatchingProductionTests(OrdinaryMatchingProductionFixture fixture)
    : IClassFixture<OrdinaryMatchingProductionFixture>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;

    [Fact]
    public async Task RiderCreateRideReservesAnAuthenticatedDriverAndDriverAcceptanceReachesTrip()
    {
        var driver = await fixture.OnlineDriverAsync(Lat, Lon);
        var rider = "ordinary-rider-" + Guid.NewGuid().ToString("N");
        var riderToken = fixture.Token(rider, "Rider");
        using var created = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post, "/rides",
            new { pickup = new { latitude = Lat, longitude = Lon }, dropoff = new { latitude = Lat + 0.01, longitude = Lon + 0.01 } },
            riderToken, "create-" + Guid.NewGuid().ToString("N"));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = (await OrdinaryMatchingProductionFixture.JsonAsync(created)).GetProperty("tripId").GetGuid();

        var assigned = await OrdinaryMatchingProductionFixture.WaitForTripAsync(fixture.Trip, tripId, "DRIVER_RESERVED", riderToken);
        Assert.Equal(driver.DriverId, assigned.GetProperty("assignedDriverId").GetString());
        var reservationId = assigned.GetProperty("reservationId").GetGuid();

        using var stateResponse = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Get,
            "/driver/state", null, driver.Token);
        Assert.Equal(HttpStatusCode.OK, stateResponse.StatusCode);
        var state = await OrdinaryMatchingProductionFixture.JsonAsync(stateResponse);
        Assert.Equal("RESERVED", state.GetProperty("status").GetString());
        Assert.Equal(reservationId, state.GetProperty("currentReservationId").GetGuid());
        Assert.Equal(tripId, state.GetProperty("currentTripId").GetGuid());
        var driverVersion = state.GetProperty("version").GetInt32();

        using var accepted = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Post,
            $"/driver/trips/{tripId}/accept", new
            {
                operationId = Guid.NewGuid(), reservationId, matchingRound = 0,
                expectedVersion = driverVersion, correlationId = tripId.ToString("D")
            }, driver.Token);
        Assert.Equal(HttpStatusCode.OK, accepted.StatusCode);
        var acceptedTrip = await OrdinaryMatchingProductionFixture.WaitForTripAsync(fixture.Trip, tripId,
            "DRIVER_ACCEPTED", riderToken);
        Assert.Equal(driver.DriverId, acceptedTrip.GetProperty("assignedDriverId").GetString());
        Assert.Equal(reservationId, acceptedTrip.GetProperty("reservationId").GetGuid());
    }

    [Fact]
    public async Task PreAcceptanceReleaseOpensCanonicalRoundAndReservesThroughProductionPath()
    {
        var first = await fixture.OnlineDriverAsync(Lat, Lon);
        var rider = "ordinary-rematch-" + Guid.NewGuid().ToString("N");
        var riderToken = fixture.Token(rider, "Rider");
        using var created = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post, "/rides",
            new { pickup = new { latitude = Lat, longitude = Lon }, dropoff = new { latitude = Lat + 0.01, longitude = Lon + 0.01 } },
            riderToken, "create-" + Guid.NewGuid().ToString("N"));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = (await OrdinaryMatchingProductionFixture.JsonAsync(created)).GetProperty("tripId").GetGuid();
        var assigned = await OrdinaryMatchingProductionFixture.WaitForTripAsync(fixture.Trip, tripId,
            "DRIVER_RESERVED", riderToken);
        var oldReservation = assigned.GetProperty("reservationId").GetGuid();
        Assert.Equal(first.DriverId, assigned.GetProperty("assignedDriverId").GetString());

        await fixture.OnlineDriverAsync(Lat + 0.001, Lon + 0.001);
        using var stateResponse = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Get,
            "/driver/state", null, first.Token);
        var driverVersion = (await OrdinaryMatchingProductionFixture.JsonAsync(stateResponse))
            .GetProperty("version").GetInt32();
        using var released = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Post,
            "/internal/driver/reservations/release", new
            {
                operationId = Guid.NewGuid(), tripId, driverId = first.DriverId, reservationId = oldReservation,
                matchingRound = 0, expectedVersion = driverVersion,
                correlationId = tripId.ToString("D"), schemaVersion = 1
            }, fixture.Token("trip-service", "TripService"));
        Assert.Equal(HttpStatusCode.OK, released.StatusCode);

        var rematched = await OrdinaryMatchingProductionFixture.WaitForTripRoundAsync(fixture.Trip, tripId, 1,
            "DRIVER_RESERVED", riderToken);
        var newReservation = rematched.GetProperty("reservationId").GetGuid();
        Assert.NotEqual(oldReservation, newReservation);
        Assert.NotNull(rematched.GetProperty("assignedDriverId").GetString());

        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var rounds = await matching.MatchingRounds.AsNoTracking()
            .Where(x => x.TripId == tripId).OrderBy(x => x.MatchingRound).ToListAsync();
        Assert.Equal(2, rounds.Count);
        Assert.Equal("RESERVED", rounds[0].Status);
        Assert.Equal(oldReservation, rounds[0].WinningReservationId);
        Assert.Equal("RESERVED", rounds[1].Status);
        Assert.Equal(newReservation, rounds[1].WinningReservationId);
        for (var attempt = 0; attempt < 120; attempt++)
        {
            if (!await matching.MatchingOutbox.AsNoTracking().AnyAsync(x =>
                x.TripId == tripId && x.DeliveryState != "SENT")) break;
            await Task.Delay(250);
        }
        var outbox = await matching.MatchingOutbox.AsNoTracking().Where(x => x.TripId == tripId).ToListAsync();
        Assert.Contains(outbox, x => x.MessageType == "MatchingProgressed" &&
            JsonDocument.Parse(x.EnvelopeJson).RootElement.GetProperty("payload")
                .GetProperty("Status").GetString() == "RESERVED");
        Assert.All(outbox, x => Assert.Equal("SENT", x.DeliveryState));
    }

    [Fact]
    public async Task NoDriverExhaustsAllStagesAndTripReachesMatchFailed()
    {
        var rider = "ordinary-no-driver-" + Guid.NewGuid().ToString("N");
        var riderToken = fixture.Token(rider, "Rider");
        // Far from every seeded driver: all three server-owned stages exhaust.
        using var created = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post, "/rides",
            new { pickup = new { latitude = 0.0, longitude = 0.0 }, dropoff = new { latitude = 0.01, longitude = 0.01 } },
            riderToken, "create-" + Guid.NewGuid().ToString("N"));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = (await OrdinaryMatchingProductionFixture.JsonAsync(created)).GetProperty("tripId").GetGuid();

        var failed = await OrdinaryMatchingProductionFixture.WaitForTripAsync(fixture.Trip, tripId, "MATCH_FAILED", riderToken);
        Assert.Equal(0, failed.GetProperty("matchingRound").GetInt32());
        Assert.Null(failed.GetProperty("assignedDriverId").GetString());
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var outbox = await matching.MatchingOutbox.AsNoTracking()
            .SingleAsync(x => x.TripId == tripId && x.MessageType == "MatchingFailed");
        Assert.Equal("SENT", outbox.DeliveryState);
        Assert.NotNull(outbox.ConfirmedAt);
        // Every durable stage fact is published by the production relay; the
        // terminal row above is not the only progress source. The relay claims
        // by MessageId, so terminal delivery can precede a progress row.
        for (var attempt = 0; attempt < 120; attempt++)
        {
            if (!await matching.MatchingOutbox.AsNoTracking().AnyAsync(x =>
                x.TripId == tripId && x.DeliveryState != "SENT")) break;
            await Task.Delay(250);
        }
        var progress = await matching.MatchingOutbox.AsNoTracking()
            .Where(x => x.TripId == tripId && x.MessageType == "MatchingProgressed").ToListAsync();
        Assert.NotEmpty(progress);
        Assert.All(progress, row => Assert.Equal("SENT", row.DeliveryState));
    }

    [Fact]
    public async Task ServiceAuthorityEndpointsRejectMissingOrWrongPrincipals()
    {
        var body = new { tripId = Guid.NewGuid(), matchingRound = 0 };
        using var anonymous = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post,
            "/internal/trip/candidate-start/check", body, null);
        Assert.Equal(HttpStatusCode.Unauthorized, anonymous.StatusCode);
        using var rider = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post,
            "/internal/trip/candidate-start/check", body, fixture.Token("rider", "Rider"));
        Assert.Equal(HttpStatusCode.Forbidden, rider.StatusCode);
        using var wrongService = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post,
            "/internal/trip/candidate-start/check", body, fixture.Token("trip-service", "TripService"));
        Assert.Equal(HttpStatusCode.Forbidden, wrongService.StatusCode);

        var reserve = new
        {
            operationId = Guid.NewGuid(), tripId = Guid.NewGuid(), driverId = "driver", reservationId = Guid.NewGuid(),
            matchingRound = 0, expectedVersion = 0, correlationId = "probe", schemaVersion = 1
        };
        using var noToken = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Post,
            "/internal/driver/reservations/reserve", reserve, null);
        Assert.Equal(HttpStatusCode.Unauthorized, noToken.StatusCode);
        using var wrongRole = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Post,
            "/internal/driver/reservations/reserve", reserve, fixture.Token("trip-service", "TripService"));
        Assert.Equal(HttpStatusCode.Forbidden, wrongRole.StatusCode);
        using var wrongSubject = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Post,
            "/internal/driver/reservations/reserve", reserve, fixture.Token("not-matching", "MatchingService"));
        Assert.Equal(HttpStatusCode.Forbidden, wrongSubject.StatusCode);
    }

    [Fact]
    public async Task Replayed_ride_requested_after_reservation_keeps_one_round_attempt_and_reservation()
    {
        var driver = await fixture.OnlineDriverAsync(Lat, Lon);
        var riderToken = fixture.Token("ordinary-replay-rider-" + Guid.NewGuid().ToString("N"), "Rider");
        var capture = fixture.CaptureNextRideRequestedAsync(TimeSpan.FromSeconds(30));
        using var created = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Post, "/rides",
            new { pickup = new { latitude = Lat, longitude = Lon }, dropoff = new { latitude = Lat + 0.01, longitude = Lon + 0.01 } },
            riderToken, "create-" + Guid.NewGuid().ToString("N"));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var tripId = (await OrdinaryMatchingProductionFixture.JsonAsync(created)).GetProperty("tripId").GetGuid();
        var committedMessage = await capture;
        var assigned = await OrdinaryMatchingProductionFixture.WaitForTripAsync(fixture.Trip, tripId,
            "DRIVER_RESERVED", riderToken);
        var reservationId = assigned.GetProperty("reservationId").GetGuid();
        Assert.Equal(driver.DriverId, assigned.GetProperty("assignedDriverId").GetString());

        Guid winning;
        Guid attemptReservation;
        await using (var matching = new MatchingDbContext(fixture.MatchingOptions))
        {
            Assert.Equal(1, await matching.MatchingInputs.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingRounds.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingAttempts.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingReceipts.CountAsync(x => x.TripId == tripId));
            winning = (await matching.MatchingRounds.SingleAsync(x => x.TripId == tripId)).WinningReservationId!.Value;
            attemptReservation = (await matching.MatchingAttempts.SingleAsync(x => x.TripId == tripId)).ReservationId;
        }
        Assert.Equal(reservationId, winning);
        Assert.Equal(reservationId, attemptReservation);

        var before = await fixture.IntakeStatsAsync();
        Assert.Equal("quorum", before.Type);
        await fixture.RepublishRideRequestedAsync(committedMessage.Body, committedMessage.MessageId);
        BrokerQueueStats after;
        for (var attempt = 0; ; attempt++)
        {
            after = await fixture.IntakeStatsAsync();
            if (after.Delivered > before.Delivered || attempt >= 40) break;
            await Task.Delay(250);
        }
        Assert.True(after.Delivered > before.Delivered,
            $"duplicate delivery not observed: before={before.Delivered} after={after.Delivered}");

        await using (var matching = new MatchingDbContext(fixture.MatchingOptions))
        {
            Assert.Equal(1, await matching.MatchingInputs.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingRounds.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingAttempts.CountAsync(x => x.TripId == tripId));
            Assert.Equal(1, await matching.MatchingReceipts.CountAsync(x => x.TripId == tripId));
            Assert.Equal(reservationId,
                (await matching.MatchingRounds.SingleAsync(x => x.TripId == tripId)).WinningReservationId!.Value);
            Assert.Equal(reservationId,
                (await matching.MatchingAttempts.SingleAsync(x => x.TripId == tripId)).ReservationId);
        }

        using var tripResponse = await OrdinaryMatchingProductionFixture.Send(fixture.Trip, HttpMethod.Get,
            $"/rides/{tripId}", null, riderToken);
        var trip = await OrdinaryMatchingProductionFixture.JsonAsync(tripResponse);
        Assert.Equal("DRIVER_RESERVED", trip.GetProperty("state").GetString());
        Assert.Equal(reservationId, trip.GetProperty("reservationId").GetGuid());
        Assert.Equal(driver.DriverId, trip.GetProperty("assignedDriverId").GetString());
        using var stateResponse = await OrdinaryMatchingProductionFixture.Send(fixture.Driver, HttpMethod.Get,
            "/driver/state", null, driver.Token);
        var state = await OrdinaryMatchingProductionFixture.JsonAsync(stateResponse);
        Assert.Equal(reservationId, state.GetProperty("currentReservationId").GetGuid());
        Assert.Equal(tripId, state.GetProperty("currentTripId").GetGuid());
    }
}
