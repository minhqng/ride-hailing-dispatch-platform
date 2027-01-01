extern alias DriverSvc;
extern alias MatchingSvc;

using DotNet.Testcontainers.Builders;
using DotNet.Testcontainers.Containers;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RabbitMQ.Client;
using Testcontainers.PostgreSql;
using D = DriverSvc::Driver.Infrastructure.Persistence;
using M = MatchingSvc::Matching.Infrastructure.Persistence;
using Options = DriverSvc::DriverMatchingRelay.IsolatedRelayOptions;
using MA = MatchingSvc::Matching.Application;
using RideHailing.Messaging;
using Microsoft.AspNetCore.Hosting;
using System.Text.Json;

namespace DriverMatching.Integration;

public sealed class RelayBrokerFixture : IAsyncLifetime
{
    private readonly string id = Guid.NewGuid().ToString("N");
    private readonly string password = Guid.NewGuid().ToString("N");
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private IContainer broker = null!;
    public SharedRedisHost Redis { get; } = new();
    public Options Settings { get; private set; } = null!;

    public async Task InitializeAsync()
    {
        broker = new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", "relay_test")
            .WithEnvironment("RABBITMQ_DEFAULT_PASS", password)
            .WithEnvironment("RABBITMQ_DEFAULT_VHOST", "b-relay-test-" + id)
            .WithPortBinding(5672, true)
            .WithWaitStrategy(Wait.ForUnixContainer().UntilMessageIsLogged("Server startup complete"))
            .Build();
        await postgres.StartAsync();
        await broker.StartAsync();
        await Redis.InitializeAsync();
        Settings = new()
        {
            Enabled = true, IsolationId = id,
            Host = Environment.GetEnvironmentVariable("RABBIT_TEST_HOST") ?? broker.Hostname,
            Port = broker.GetMappedPublicPort(5672), UserName = "relay_test", Password = password,
            VirtualHost = "b-relay-test-" + id, Exchange = "b-relay-test-" + id,
            RoutingKey = "b-relay-test-" + id + ".sink",
            ApprovedEvents = ["DriverAvailable", "DriverOffline", "DriverReserved", "DriverReservationReleased"],
            LeaseSeconds = 15, PublishSeconds = 2, SettlementSeconds = 2, RetrySeconds = 1
        };
    }

    public async Task<IConnection> ConnectAsync()
    {
        var o = Settings;
        return await new ConnectionFactory { HostName = o.Host, Port = o.Port, VirtualHost = o.VirtualHost,
            UserName = o.UserName, Password = o.Password, AutomaticRecoveryEnabled = false }.CreateConnectionAsync();
    }

    public void ConfigureHost(IWebHostBuilder builder, string databaseName, string connectionString, string[] events)
    {
        builder.UseEnvironment(Options.EnvironmentName).UseSetting("ConnectionStrings:" + databaseName, connectionString);
        foreach (var property in JsonSerializer.SerializeToElement(Settings with { ApprovedEvents = events }).EnumerateObject())
        {
            if (property.Value.ValueKind == JsonValueKind.Array)
            {
                var index = 0;
                foreach (var value in property.Value.EnumerateArray()) builder.UseSetting($"IsolatedOutboxRelay:{property.Name}:{index++}", value.GetString());
            }
            else builder.UseSetting("IsolatedOutboxRelay:" + property.Name, property.Value.ToString());
        }
    }

    public async Task<(IConnection Connection, IChannel Channel)> SinkAsync(bool bound = true)
    {
        var connection = await ConnectAsync();
        var channel = await connection.CreateChannelAsync();
        await channel.ExchangeDeclareAsync(Settings.Exchange, ExchangeType.Direct, durable: false, autoDelete: false);
        await channel.QueueDeclareAsync(Settings.Exchange, durable: true, exclusive: false, autoDelete: false);
        await channel.QueuePurgeAsync(Settings.Exchange);
        await channel.QueueUnbindAsync(Settings.Exchange, Settings.Exchange, Settings.RoutingKey);
        if (bound) await channel.QueueBindAsync(Settings.Exchange, Settings.Exchange, Settings.RoutingKey);
        return (connection, channel);
    }

    private async Task<string> DatabaseAsync()
    {
        var original = new NpgsqlConnectionStringBuilder(postgres.GetConnectionString());
        original.Host = Environment.GetEnvironmentVariable("POSTGRES_TEST_HOST") ?? original.Host;
        await using var admin = new NpgsqlConnection(original.ConnectionString);
        await admin.OpenAsync();
        var name = "relay_" + Guid.NewGuid().ToString("N");
        await using var command = new NpgsqlCommand($"CREATE DATABASE \"{name}\"", admin);
        await command.ExecuteNonQueryAsync();
        original.Database = name;
        return original.ConnectionString;
    }

    public async Task<DbContextOptions<D.DriverDbContext>> DriverAsync()
    {
        var options = new DbContextOptionsBuilder<D.DriverDbContext>().UseNpgsql(await DatabaseAsync()).Options;
        await using var db = new D.DriverDbContext(options);
        await db.Database.MigrateAsync();
        return options;
    }

    public async Task<DbContextOptions<M.MatchingDbContext>> MatchingAsync()
    {
        var options = new DbContextOptionsBuilder<M.MatchingDbContext>().UseNpgsql(await DatabaseAsync()).Options;
        await using var db = new M.MatchingDbContext(options);
        await db.Database.MigrateAsync();
        return options;
    }

    public async Task<M.MatchingOutboxRecord> TerminalIntentAsync(DbContextOptions<M.MatchingDbContext> options, TimeProvider clock,
        string correlation = "matching-original")
    {
        await Redis.FlushAsync();
        var trip = Guid.NewGuid();
        var input = new MessageEnvelopeV1<MA.RideRequested>(Guid.NewGuid(), "RideRequested", 1, clock.GetUtcNow(),
            correlation, "request-command", trip.ToString("D"), 1, new(trip, 4, 10.7, 106.6));
        Assert.True((await new MA.RideRequestedIntakeService(options, MatchingSvc::Matching.Domain.ProgressiveMatchingPolicy.Default, clock).AcceptAsync(input)).AckEligible);
        var service = new MA.ProgressiveMatchingService(options, new MatchingSvc::Matching.Infrastructure.CandidateDiscoveryAdapter(Redis.Mux), new Permit(), clock);
        for (var stage = 0; stage < 3; stage++) await service.OpenStageAsync(trip, 4, stage);
        var before = (await service.InspectAsync(trip, 4))!;
        Assert.Equal("NO_DRIVER", (await service.CompleteNoDriverAsync(trip, 4, before.WorkflowVersion)).State!.RoundStatus);
        await using var db = new M.MatchingDbContext(options);
        // Relay transport fixtures exercise the immutable terminal intent;
        // per-stage progress rows have their own focused coverage.
        await db.MatchingOutbox.Where(x => x.MessageType == "MatchingProgressed").ExecuteDeleteAsync();
        return await db.MatchingOutbox.AsNoTracking().SingleAsync();
    }

    private sealed class Permit : MA.ICandidateStartGate
    {
        public Task<MA.CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) => Task.FromResult(MA.CandidateStartVerdict.Permitted);
    }

    public async Task DisposeAsync()
    {
        await Redis.DisposeAsync();
        if (broker is not null) await broker.DisposeAsync();
        await postgres.DisposeAsync();
    }
}
