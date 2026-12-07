extern alias DriverSvc;
extern alias PaymentSvc;

using DriverSvc::Driver.Infrastructure;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using StackExchange.Redis;
using System.Security.Claims;
using System.Text.Encodings.Web;
using Npgsql;
using Testcontainers.PostgreSql;
using Testcontainers.Redis;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Test-only bearer scheme for the Driver internal endpoints. It maps two
// exact configured credentials to the CleanupExecutor and TripService service
// principals and stands in for the production Identity token issuer (declared
// AUTH_RUNTIME_DEPENDENCY in both services). It never grants a Driver role,
// never mints a Driver identity, and lives under tests/ only.
public sealed class BearerCleanupExecutorOptions : AuthenticationSchemeOptions
{
    public const string TestCleanupBearerToken = "test-cleanup-executor-bearer";
    public const string TestTripServiceBearerToken = "test-trip-service-bearer";
    public const string TripServiceSubject = "trip-service-e2e";
}

public sealed class BearerCleanupExecutorHandler(
    IOptionsMonitor<BearerCleanupExecutorOptions> options,
    ILoggerFactory logger,
    UrlEncoder encoder) : AuthenticationHandler<BearerCleanupExecutorOptions>(options, logger, encoder)
{
    public new const string Scheme = "TestBearerCleanupExecutor";

    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        var authorization = Request.Headers.Authorization.FirstOrDefault();
        var isBearer = authorization?.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase) == true;
        if (!isBearer)
            return Task.FromResult(AuthenticateResult.NoResult());

        var token = authorization!["Bearer ".Length..].Trim();
        string? subject;
        string role;
        if (string.Equals(token, BearerCleanupExecutorOptions.TestCleanupBearerToken, StringComparison.Ordinal))
        {
            subject = "trip-cleanup-executor";
            role = DriverSvc::Driver.Application.DriverIdentity.CleanupExecutorRole;
        }
        else if (string.Equals(token, BearerCleanupExecutorOptions.TestTripServiceBearerToken, StringComparison.Ordinal))
        {
            subject = BearerCleanupExecutorOptions.TripServiceSubject;
            role = "TripService";
        }
        else return Task.FromResult(AuthenticateResult.NoResult());

        var claims = new List<Claim>
        {
            new(ClaimTypes.NameIdentifier, subject),
            new("sub", subject),
            new(ClaimTypes.Role, role),
            new("role", role),
        };
        var principal = new ClaimsPrincipal(new ClaimsIdentity(claims, Scheme));
        return Task.FromResult(AuthenticateResult.Success(
            new AuthenticationTicket(principal, Scheme)));
    }
}

// Real cross-service cleanup E2E infrastructure: PostgreSQL containers for the
// Trip, Driver and Payment owned databases plus real Redis for the Driver
// projection, and production entrypoints for Driver and Payment behind
// WebApplicationFactory. Trip hosts are created per test (they are cheap);
// the cleanup executor is pumped deterministically with the REAL production
// HTTP authority adapters bound to the in-process service servers.
[CollectionDefinition(Name)]
public sealed class TripCleanupE2ECollection : ICollectionFixture<TripCleanupE2EFixture>
{
    public const string Name = "trip-cleanup-e2e";
}

public sealed class TripCleanupE2EFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _tripPostgres = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("trip_e2e_db").WithUsername("trip_e2e_app").WithPassword("trip-e2e-test-only")
        .Build();
    private readonly PostgreSqlContainer _driverPostgres = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("driver_e2e_db").WithUsername("driver_e2e_app").WithPassword("driver-e2e-test-only")
        .Build();
    private readonly PostgreSqlContainer _paymentPostgres = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("payment_e2e_db").WithUsername("payment_e2e_app").WithPassword("payment-e2e-test-only")
        .Build();
    private readonly RedisContainer _redis = new RedisBuilder("redis:8.10.2").Build();

    private NpgsqlDataSource? _tripDataSource;

    public WebApplicationFactory<DriverSvc::Program> DriverHost { get; private set; } = null!;
    public WebApplicationFactory<PaymentSvc::Program> PaymentHost { get; private set; } = null!;

    /// <summary>Trip connection string used by per-test Trip hosts.</summary>
    public string TripConnectionString => _tripPostgres.GetConnectionString();

    private string DriverConnectionString => _driverPostgres.GetConnectionString();
    /// <summary>Driver connection string for direct evidence assertions/seeding.</summary>
    public string DriverDatabaseConnectionString => DriverConnectionString;
    /// <summary>Payment connection string for direct ledger assertions.</summary>
    public string PaymentConnectionString => _paymentPostgres.GetConnectionString();

    /// <summary>Trip-owned data source for seeding and executor pumping.</summary>
    public NpgsqlDataSource TripDataSource => _tripDataSource!;

    /// <summary>
    /// Wipes cleanup rows in the shared Trip E2E database for a deterministic
    /// next test. Each Trip host pumps its cleanup executor at startup;
    /// leftover rows from a previous test would otherwise be claimed by the
    /// WAF host's startup drain.
    /// </summary>
    public async Task WipeCleanupDataAsync()
    {
        await using var connection = await _tripDataSource!.OpenConnectionAsync();
        // Every Trip-owned child table declares its trips FK as Restrict, so
        // the wipe must remove ALL of them before the parent row. Deleting
        // only the two tables the first tests happened to need left any test
        // that creates a pickup challenge (a real assignment does) failing
        // here with 23001 instead of exercising the code under test. Child
        // rows go first; the order below is most-dependent first.
        await using var command = connection.CreateCommand();
        command.CommandText = """
            DELETE FROM trip_chat_reads;
            DELETE FROM trip_chat_messages;
            DELETE FROM trip_ratings;
            DELETE FROM cash_collections;
            DELETE FROM trip_message_receipts;
            DELETE FROM trip_pickup_challenges;
            DELETE FROM trip_cleanup_intents;
            DELETE FROM trip_replacement_admissions;
            DELETE FROM trip_outbox;
            DELETE FROM trip_sagas;
            DELETE FROM trip_driver_operations;
            DELETE FROM trips;
            DELETE FROM ride_create_keys;
            """;
        await command.ExecuteNonQueryAsync();
    }

    public IConnectionMultiplexer Mux { get; private set; } = null!;

    public DbContextOptions<DriverDbContext> DriverDbContextOptions() =>
        new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql(DriverConnectionString).Options;

    public async Task InitializeAsync()
    {
        await _tripPostgres.StartAsync();
        await _driverPostgres.StartAsync();
        await _paymentPostgres.StartAsync();
        await _redis.StartAsync();

        _tripDataSource = NpgsqlDataSource.Create(TripConnectionString);
        await using (var tripDb = new TripDbContext(
            new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(TripConnectionString).Options))
        {
            await tripDb.Database.MigrateAsync();
        }

        await using (var driverDb = new DriverDbContext(DriverDbContextOptions()))
        {
            await driverDb.Database.MigrateAsync();
        }

        // The Payment schema initializer is a hosted service on the real
        // host; creating the tables here makes the operations table exist
        // before the first drain regardless of host startup ordering.
        await using (var paymentConnection = new NpgsqlConnection(PaymentConnectionString))
        {
            await paymentConnection.OpenAsync();
            var paymentSchema = await File.ReadAllTextAsync(Path.Combine(
                AppContext.BaseDirectory, "payment-schema.sql"));
            await using var command = new NpgsqlCommand(paymentSchema, paymentConnection);
            await command.ExecuteNonQueryAsync();
        }

        // Real Driver hosts need the projection function present (same
        // convention as SharedRedisHost in DriverMatching.Integration).
        Mux = await ConnectionMultiplexer.ConnectAsync(
            _redis.GetConnectionString() + ",allowAdmin=true");
        var updater = new DriverProjectionUpdater(Mux, new DriverProjectionRedisOptions());
        Assert.True(await updater.EnsureFunctionAsync());

        // The real Payment entrypoint with its owned PostgreSQL database.
        // Development environment keeps the simulator surface mapped; the
        // production schema comes from the owned Payment database.
        PaymentHost = new WebApplicationFactory<PaymentSvc::Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(
                new Dictionary<string, string?>
                {
                    ["ConnectionStrings:Payment"] = PaymentConnectionString,
                }));
            builder.ConfigureTestServices(services =>
            {
                services.AddSingleton(NpgsqlDataSource.Create(PaymentConnectionString));
                services.AddSingleton<PaymentSvc::Payment.Persistence.PaymentRepository>();
            });
        });
        _ = await PaymentHost.CreateClient().GetAsync("/health/live");

        // The real Driver entrypoint with its owned PostgreSQL database and
        // the real Redis projection; test-only bearer scheme stands in for
        // the production Identity token issuer on the internal release
        // endpoint (AUTH_RUNTIME_DEPENDENCY). No test header magic: the
        // executor sends its real Authorization: Bearer credential.
        DriverHost = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(
                new Dictionary<string, string?>
                {
                    ["ConnectionStrings:DriverDatabase"] = DriverConnectionString,
                    ["ServiceIdentity:TripServiceSubject"] = BearerCleanupExecutorOptions.TripServiceSubject,
                    ["ServiceIdentity:MatchingServiceSubject"] = "matching-service-e2e",
                }));
            builder.ConfigureTestServices(services =>
            {
                services.AddDbContext<DriverDbContext>(options =>
                    options.UseNpgsql(DriverConnectionString));
                services.AddSingleton<TimeProvider>(TimeProvider.System);
                // Scoped to mirror the production graph in Driver Program; a
                // singleton lifetime would capture the scoped
                // DbContextOptions and fail DI scope validation.
                services.AddScoped<IDriverReservationProjection, RedisDriverReservationProjection>();
                services.AddScoped<DriverSvc::Driver.Application.ReserveDriverService>();
                services.AddScoped<DriverSvc::Driver.Application.ReleaseDriverService>();
                services.AddScoped<DriverSvc::Driver.Application.GoOfflineService>();
                services.AddScoped<DriverSvc::Driver.Application.GoOnlineService>();
                services.AddScoped<DriverSvc::Driver.Application.DriverStateReader>();
                services.AddScoped<DriverSvc::Driver.Application.QueryReservationOutcomeService>();

                services.AddAuthentication(options =>
                {
                    options.DefaultAuthenticateScheme = BearerCleanupExecutorHandler.Scheme;
                    options.DefaultChallengeScheme = BearerCleanupExecutorHandler.Scheme;
                }).AddScheme<BearerCleanupExecutorOptions, BearerCleanupExecutorHandler>(
                    BearerCleanupExecutorHandler.Scheme, _ => { });

                var muxDescriptor = services.SingleOrDefault(
                    d => d.ServiceType == typeof(IConnectionMultiplexer));
                if (muxDescriptor is not null)
                {
                    services.Remove(muxDescriptor);
                }

                var updaterDescriptor = services.SingleOrDefault(
                    d => d.ServiceType == typeof(DriverProjectionUpdater));
                if (updaterDescriptor is not null)
                {
                    services.Remove(updaterDescriptor);
                }

                services.AddSingleton(Mux);
                services.AddSingleton(new DriverProjectionUpdater(
                    Mux, new DriverProjectionRedisOptions()));
            });
        });
        _ = await DriverHost.CreateClient().GetAsync("/health/live");
    }

    public async Task DisposeAsync()
    {
        Mux.Dispose();
        await DriverHost.DisposeAsync();
        await PaymentHost.DisposeAsync();
        _tripDataSource?.Dispose();
        await _tripPostgres.DisposeAsync();
        await _driverPostgres.DisposeAsync();
        await _paymentPostgres.DisposeAsync();
        await _redis.DisposeAsync();
    }
}
