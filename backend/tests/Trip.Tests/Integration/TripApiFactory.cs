using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Trip.Infrastructure.Persistence;
using Trip.Tests.TestAuth;

namespace Trip.Tests.Integration;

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

    public HttpClient CreateClientWithDatabase(string connectionString) =>
        CreateHostWithDatabase(connectionString).CreateClient();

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

    public WebApplicationFactory<Program> CreateRescueHost(string connectionString) =>
        CreateHostWithDatabase(connectionString).WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("ConnectionStrings:TripDatabase", connectionString);
            builder.UseSetting("ReplacementTransport:Enabled", "true");
            builder.UseSetting("ServiceIdentity:MatchingServiceSubject", "matching-service");
            builder.UseSetting("DriverReplacementEvidence:BaseUrl", "http://driver:8080");
            builder.UseSetting("DriverReplacementEvidence:BearerToken", "rescue-test-trip-service-token");
        });
}
