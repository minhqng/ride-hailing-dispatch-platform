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
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;
using TripSvc::Trip.Infrastructure.Persistence;

namespace DriverMatching.Integration;

/// <summary>
/// Real Trip outbox -> RabbitMQ -> Matching cancellation consumer -> PostgreSQL
/// proof for a round admitted before the executor was disabled. It is the
/// exact #95 scenario: the round is PROCESSING with no attempts.
/// </summary>
public sealed class MatchingCancellationProductionFixture : IAsyncLifetime
{
    private const string Issuer = "cancel-e2e-issuer";
    private const string Audience = "cancel-e2e-api";
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private IContainer broker = null!;
    private readonly string brokerPassword = Guid.NewGuid().ToString("N");
    private WebApplicationFactory<TripSvc::Program> tripHost = null!;
    private WebApplicationFactory<MatchingSvc::Program> matchingHost = null!;
    private Dictionary<string, string?> matchingSettings = null!;
    public HttpClient Trip { get; private set; } = null!;
    public HttpClient Matching { get; private set; } = null!;
    public string Key { get; } = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
    public DbContextOptions<TripDbContext> TripOptions { get; private set; } = null!;
    public DbContextOptions<MatchingDbContext> MatchingOptions { get; private set; } = null!;
    private string tripConnection = "", matchingConnection = "";

    public async Task InitializeAsync()
    {
        await postgres.StartAsync();
        var admin = Resolve(postgres.GetConnectionString());
        tripConnection = await CreateDatabaseAsync(admin, "cancel_trip");
        matchingConnection = await CreateDatabaseAsync(admin, "cancel_matching");
        TripOptions = Options<TripDbContext>(tripConnection);
        MatchingOptions = Options<MatchingDbContext>(matchingConnection);

        broker = new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", "cancel_e2e")
            .WithEnvironment("RABBITMQ_DEFAULT_PASS", brokerPassword)
            .WithPortBinding(5672, true)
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
            ["Messaging:Username"] = "cancel_e2e",
            ["Messaging:Password"] = brokerPassword,
            ["Messaging:Tls"] = "false",
        };
        var tripSettings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:TripDatabase"] = tripConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Messaging:Enabled"] = "true",
            ["Cleanup:Enabled"] = "false",
            ["DriverRuntime:RecoveryEnabled"] = "false",
            ["ReplacementTransport:Enabled"] = "false",
            ["MatchingAdmission:Enabled"] = "false",
        };
        tripHost = new WebApplicationFactory<TripSvc::Program>().WithWebHostBuilder(b => Configure(b, tripSettings));
        Trip = Start(tripHost);
        await WaitReadyAsync(Trip, "trip");

        matchingSettings = new Dictionary<string, string?>(common)
        {
            ["ConnectionStrings:MatchingDatabase"] = matchingConnection,
            ["DatabaseMigrate:OnStartup"] = "true",
            ["Matching:Ordinary:Enabled"] = "false",
            ["Matching:ReplacementAuthority:Enabled"] = "false",
        };
        matchingHost = CreateMatchingHost();
        Matching = Start(matchingHost);
        await WaitReadyAsync(Matching, "matching");
    }

    private string BrokerHost => Environment.GetEnvironmentVariable("RABBIT_TEST_HOST") ?? broker.Hostname;
    private int BrokerPort => broker.GetMappedPublicPort(5672);

    public WebApplicationFactory<MatchingSvc::Program> CreateMatchingHost() =>
        new WebApplicationFactory<MatchingSvc::Program>().WithWebHostBuilder(b => Configure(b, matchingSettings));

    public async Task<HttpClient> RestartMatchingAsync()
    {
        Matching.Dispose();
        await matchingHost.DisposeAsync();
        matchingHost = CreateMatchingHost();
        Matching = Start(matchingHost);
        await WaitReadyAsync(Matching, "matching");
        return Matching;
    }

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
            UserName = "cancel_e2e", Password = brokerPassword, AutomaticRecoveryEnabled = false
        };
        await using var connection = await factory.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
    }

    public async Task<Guid> SeedMatchingTripAsync()
    {
        var rider = "cancel-rider-" + Guid.NewGuid().ToString("N");
        var tripId = Guid.NewGuid();
        var now = DateTime.UtcNow;
        await using (var db = new TripDbContext(TripOptions))
        {
            await db.Database.MigrateAsync();
            var trip = TripSvc::Trip.Domain.Trip.Create(tripId, rider,
                new TripSvc::Trip.Domain.GeoPoint(10.762, 106.682),
                new TripSvc::Trip.Domain.GeoPoint(10.772, 106.692),
                new TripSvc::Trip.Domain.FareSnapshot(185000, "VND", "v1", now), now);
            await new TripSvc::Trip.Infrastructure.Persistence.TripRepository(db).AddAsync(trip);
        }

        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            DateTimeOffset.UtcNow, "cancel-flow", "seed-command", tripId.ToString("D"), 1,
            new RideRequested(tripId, 0, 10.762, 106.682));
        var accepted = await new RideRequestedIntakeService(MatchingOptions,
            ProgressiveMatchingPolicy.Default, TimeProvider.System).AcceptAsync(message);
        if (!accepted.AckEligible)
            throw new Xunit.Sdk.XunitException($"Seeded matching intake failed: {accepted.Kind}/{accepted.Reason}");
        return tripId;
    }

    public string Token(string subject, string role)
    {
        var claims = new List<Claim> { new("sub", subject), new("role", role) };
        return new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken(Issuer, Audience, claims,
            expires: DateTime.UtcNow.AddMinutes(10),
            signingCredentials: new SigningCredentials(new SymmetricSecurityKey(Encoding.UTF8.GetBytes(Key)),
                SecurityAlgorithms.HmacSha256)));
    }

    public static async Task<HttpResponseMessage> Send(HttpClient client, HttpMethod method, string path,
        object? body, string? token)
    {
        var request = new HttpRequestMessage(method, path);
        if (token is not null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (body is not null) request.Content = JsonContent.Create(body);
        return await client.SendAsync(request);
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

    private static async Task<string> CreateDatabaseAsync(string adminConnection, string prefix)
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
        await matchingHost.DisposeAsync();
        Trip?.Dispose();
        await tripHost.DisposeAsync();
        if (broker is not null) await broker.DisposeAsync();
        await postgres.DisposeAsync();
    }
}

public sealed class MatchingCancellationProductionTests(MatchingCancellationProductionFixture fixture)
    : IClassFixture<MatchingCancellationProductionFixture>
{
    [Fact]
    public async Task CancellationBeforeReservationTerminalizesRoundAcrossBrokerAndRestart()
    {
        var tripId = await fixture.SeedMatchingTripAsync();
        await using (var seed = new MatchingDbContext(fixture.MatchingOptions))
        {
            var round = await seed.MatchingRounds.AsNoTracking().SingleAsync(x => x.TripId == tripId);
            Assert.Equal("PROCESSING", round.Status);
            Assert.Equal(-1, round.CurrentStage);
        }

        var riderToken = fixture.Token(
            (await RiderAsync(tripId)), "Rider");
        using var cancel = await MatchingCancellationProductionFixture.Send(fixture.Trip, HttpMethod.Post,
            $"/rides/{tripId}/cancel", new { expectedVersion = 1 }, riderToken);
        Assert.Equal(HttpStatusCode.OK, cancel.StatusCode);

        long revision = 0;
        for (var attempt = 0; attempt < 120; attempt++)
        {
            await using var db = new MatchingDbContext(fixture.MatchingOptions);
            var round = await db.MatchingRounds.AsNoTracking().SingleAsync(x => x.TripId == tripId);
            if (round.Status == "CANCELLED")
            {
                Assert.True(round.CancelRequested);
                Assert.NotNull(round.CancellationSourceVersion);
                revision = round.WorkflowRevision;
                Assert.Empty(await db.MatchingAttempts.Where(x => x.TripId == tripId).ToListAsync());
                break;
            }
            await Task.Delay(250);
        }
        await using (var verify = new MatchingDbContext(fixture.MatchingOptions))
            Assert.Equal("CANCELLED", (await verify.MatchingRounds.AsNoTracking()
                .SingleAsync(x => x.TripId == tripId)).Status);

        await using (var tripDb = new TripDbContext(fixture.TripOptions))
        {
            var row = await tripDb.Outbox.AsNoTracking().SingleAsync(x => x.AggregateId == tripId &&
                x.MessageType == "MatchingCancellationRequested");
            Assert.Equal("PUBLISHED", row.Status);
            Assert.Equal("ride.matching-cancelled", row.RoutingKey);
        }

        await fixture.RestartMatchingAsync();
        await using var restarted = new MatchingDbContext(fixture.MatchingOptions);
        var persisted = await restarted.MatchingRounds.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        Assert.Equal("CANCELLED", persisted.Status);
        Assert.Equal(revision, persisted.WorkflowRevision);
        Assert.Empty(await restarted.MatchingAttempts.Where(x => x.TripId == tripId).ToListAsync());
    }

    private async Task<string> RiderAsync(Guid tripId)
    {
        await using var db = new TripDbContext(fixture.TripOptions);
        return (await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId)).RiderId;
    }
}
