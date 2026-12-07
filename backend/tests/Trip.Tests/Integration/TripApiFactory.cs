using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Trip.Infrastructure.Persistence;
using Trip.Tests.TestAuth;

namespace Trip.Tests.Integration;

// Per-host WebApplicationFactory for the REAL Trip production entrypoint.
//
// Database selection travels per-host via ConfigureTestServices: the
// production TripDbContext descriptor is removed and re-registered with one
// explicit Npgsql connection string. (Program reads its connection string at
// startup time, before WAF customizations apply, so config-based per-host
// injection cannot work; service replacement is the official per-host
// mechanism and applies at resolve time.)
//
// No process-global environment mutation is used anywhere: multiple factory
// instances coexist without sharing mutable process-global state. Test
// authentication is registered per-host and lives under tests/ only;
// production Program registers no test scheme.
public sealed class TripApiFactory : WebApplicationFactory<Program>
{
    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        // Deterministic test pricing: no Valhalla dependency and no local-time
        // surge bucket. Production defaults remain fail-closed/enabled.
        builder.UseSetting("Pricing:ValhallaBaseUrl", "");
        builder.UseSetting("Pricing:AllowStraightLineFallback", "true");
        builder.UseSetting("Pricing:Surge:Enabled", "false");

        builder.ConfigureTestServices(services =>
        {
            services.AddAuthentication(options =>
            {
                options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                options.DefaultChallengeScheme = TestAuthHandler.Scheme;
            }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(
                TestAuthHandler.Scheme, _ => { });
        });
    }

    // Creates an HttpClient whose host resolves TripDbContext against one
    // explicit PostgreSQL connection string. Each call produces an isolated
    // host; the process environment is never touched. The full migration
    // chain is applied idempotently before the client is returned, so API
    // tests exercise real migrated schema without global setup.
    public HttpClient CreateClientWithDatabase(string connectionString) =>
        CreateHostWithDatabase(connectionString).CreateClient();

    // Builds the configured host behind CreateClientWithDatabase and returns
    // it so tests can additionally resolve production services from its
    // provider (DI wiring proofs) besides driving HTTP.
    public WebApplicationFactory<Program> CreateHostWithDatabase(string connectionString)
    {
        var host = WithWebHostBuilder(builder =>
        {
            builder.ConfigureTestServices(services =>
            {
                var optionsDescriptor = services.SingleOrDefault(
                    d => d.ServiceType == typeof(DbContextOptions<TripDbContext>));
                if (optionsDescriptor is not null)
                {
                    services.Remove(optionsDescriptor);
                }

                services.AddDbContext<TripDbContext>(
                    options => options.UseNpgsql(connectionString));
            });
        });

        using (var scope = host.Services.CreateScope())
        {
            scope.ServiceProvider.GetRequiredService<TripDbContext>().Database.Migrate();
        }

        return host;
    }

    // Same real Trip host with the opt-in Ride Rescue replacement transport
    // enabled. The rescue command route and the replacement authority endpoint
    // are mapped only in this configuration (DEC-W11-REPLACEMENT-TRANSPORT §6),
    // so every rescue test states the deployment mode it exercises. Values
    // mirror the integration overlay; no real Driver call happens unless a test
    // drives the authenticated replacement precheck.
    public WebApplicationFactory<Program> CreateRescueHost(string connectionString) =>
        CreateHostWithDatabase(connectionString).WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            // The production startup gate reads the connection string decision
            // itself, so enabling the transport also requires it to be visible
            // in configuration (not only in the per-host DbContext override).
            builder.UseSetting("ConnectionStrings:TripDatabase", connectionString);
            builder.UseSetting("ReplacementTransport:Enabled", "true");
            builder.UseSetting("ServiceIdentity:MatchingServiceSubject", "matching-service");
            builder.UseSetting("DriverReplacementEvidence:BaseUrl", "http://driver:8080");
            builder.UseSetting("DriverReplacementEvidence:BearerToken", "rescue-test-trip-service-token");
        });
}
