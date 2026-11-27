using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Trip.Infrastructure.Persistence;
using Trip.Tests.TestAuth;

namespace Trip.Tests.Integration;

// Per-host Trip factory for the Rider driver-location read. The Driver
// authority is a scripted HTTP pipeline: no real Driver service or network is
// involved, but the production DriverAuthorityClient and its serialization are.
public sealed class DriverLocationApiFactory : WebApplicationFactory<Program>
{
    public const string DriverAuthorityBaseUrl = "https://driver-authority.test/";
    public const string DriverAuthorityBearer = "test-only-driver-authority-bearer";

    private static readonly Dictionary<string, string?> Settings = new()
    {
        ["Pricing:ValhallaBaseUrl"] = "",
        ["Pricing:AllowStraightLineFallback"] = "true",
        ["Pricing:Surge:Enabled"] = "false",
        ["DriverAuthority:BaseUrl"] = DriverAuthorityBaseUrl,
        ["DriverAuthority:BearerToken"] = DriverAuthorityBearer,
        ["DriverOfferSweeper:Enabled"] = "false",
    };

    private readonly string _connectionString;
    private readonly Func<HttpRequestMessage, HttpResponseMessage> _driverAuthority;

    public DriverLocationApiFactory(
        string connectionString,
        Func<HttpRequestMessage, HttpResponseMessage> driverAuthority)
    {
        _connectionString = connectionString;
        _driverAuthority = driverAuthority;
    }

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseEnvironment("Development");
        foreach (var (key, value) in Settings) builder.UseSetting(key, value);
        builder.ConfigureAppConfiguration((_, config) =>
            config.AddInMemoryCollection(Settings));

        builder.ConfigureTestServices(services =>
        {
            var optionsDescriptor = services.SingleOrDefault(
                d => d.ServiceType == typeof(DbContextOptions<TripDbContext>));
            if (optionsDescriptor is not null) services.Remove(optionsDescriptor);
            services.AddDbContext<TripDbContext>(
                options => options.UseNpgsql(_connectionString));

            services.AddAuthentication(options =>
            {
                options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                options.DefaultChallengeScheme = TestAuthHandler.Scheme;
            }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(
                TestAuthHandler.Scheme, _ => { });

            services.AddHttpClient("DriverAuthority", client =>
                {
                    client.BaseAddress = new Uri(DriverAuthorityBaseUrl);
                    client.DefaultRequestHeaders.Authorization =
                        new("Bearer", DriverAuthorityBearer);
                })
                .AddHttpMessageHandler(() =>
                    new ScriptedDriverAuthorityHandler(_driverAuthority));
        });
    }

    private sealed class ScriptedDriverAuthorityHandler(
        Func<HttpRequestMessage, HttpResponseMessage> responder) : DelegatingHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(responder(request));
    }
}
