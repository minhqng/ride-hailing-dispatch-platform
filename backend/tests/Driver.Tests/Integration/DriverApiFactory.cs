using Driver.Infrastructure;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Driver.Tests.TestAuth;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Configuration;
using Microsoft.EntityFrameworkCore;
using StackExchange.Redis;

namespace Driver.Tests.Integration;

// Per-host WebApplicationFactory for the REAL Driver production entrypoint
// with a real-Redis projection backend.
//
// Redis selection travels per-host via ConfigureTestServices: the production
// IConnectionMultiplexer + DriverProjectionUpdater descriptors are removed
// and re-registered against one explicit Testcontainers Redis multiplexer.
// No process-global environment mutation is used anywhere. Test
// authentication is registered per-host and lives under tests/ only;
// production Program registers no test scheme.
public sealed class DriverApiFactory : WebApplicationFactory<Program>
{
    private readonly IConnectionMultiplexer _mux;
    private readonly string? _driverConnectionString;
    private readonly IReadOnlyDictionary<string, string?>? _settings;

    public DriverApiFactory(
        IConnectionMultiplexer mux,
        string? driverConnectionString = null,
        IReadOnlyDictionary<string, string?>? settings = null)
    {
        _mux = mux;
        _driverConnectionString = driverConnectionString;
        _settings = settings;
    }

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        if (_settings is not null)
        {
            foreach (var (key, value) in _settings)
                builder.UseSetting(key, value);
            builder.ConfigureAppConfiguration((_, config) =>
                config.AddInMemoryCollection(_settings));
        }

        if (!string.IsNullOrWhiteSpace(_driverConnectionString))
        {
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(
                new Dictionary<string, string?>
                {
                    ["ConnectionStrings:DriverDatabase"] = _driverConnectionString,
                }));
        }

        builder.ConfigureTestServices(services =>
        {
            if (!string.IsNullOrWhiteSpace(_driverConnectionString))
            {
                // Program deliberately does not register authority services
                // without a production connection string. WebApplicationFactory
                // config is established after that startup decision, so the
                // test host supplies the same Driver-owned graph explicitly.
                services.AddDbContext<DriverDbContext>(options => options.UseNpgsql(_driverConnectionString));
                services.AddSingleton<TimeProvider>(TimeProvider.System);
                // Scoped to mirror the production graph in Driver Program
                // (the projection reads the authoritative position from the
                // Driver database; a singleton lifetime would capture the
                // scoped DbContextOptions and fail DI scope validation).
                services.AddScoped<IDriverReservationProjection, RedisDriverReservationProjection>();
                services.AddScoped<ReserveDriverService>();
                services.AddScoped<ReleaseDriverService>();
                services.AddScoped<GoOfflineService>();
                services.AddScoped<GoOnlineService>();
                services.AddScoped<DriverStateReader>();
                services.AddScoped<QueryReservationOutcomeService>();
            }

            services.AddAuthentication(options =>
            {
                options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                options.DefaultChallengeScheme = TestAuthHandler.Scheme;
            }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(
                TestAuthHandler.Scheme, _ => { });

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

            services.AddSingleton(_mux);
            services.AddSingleton(new DriverProjectionUpdater(
                _mux, new DriverProjectionRedisOptions()));
        });
    }
}
