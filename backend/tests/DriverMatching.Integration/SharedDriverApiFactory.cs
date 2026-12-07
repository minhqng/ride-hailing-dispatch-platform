extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Infrastructure;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using DriverMatching.Integration.TestAuth;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Configuration;
using Microsoft.EntityFrameworkCore;
using StackExchange.Redis;

namespace DriverMatching.Integration;

// Real Driver production entrypoint bound to the shared Testcontainers Redis.
// Test auth is test-only; production registers no test scheme.
public sealed class SharedDriverApiFactory : WebApplicationFactory<DriverSvc::Program>
{
    private readonly IConnectionMultiplexer _mux;
    private readonly string _driverConnectionString;

    public SharedDriverApiFactory(IConnectionMultiplexer mux, string driverConnectionString)
    {
        _mux = mux;
        _driverConnectionString = driverConnectionString;
    }

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(
            new Dictionary<string, string?>
            {
                ["ConnectionStrings:DriverDatabase"] = _driverConnectionString,
            }));

        builder.ConfigureTestServices(services =>
        {
            services.AddDbContext<DriverDbContext>(options => options.UseNpgsql(_driverConnectionString));
            services.AddSingleton<TimeProvider>(TimeProvider.System);
            // Scoped to mirror the production graph in Driver Program; a
            // singleton lifetime would capture the scoped DbContextOptions
            // and fail DI scope validation.
            services.AddScoped<IDriverReservationProjection, RedisDriverReservationProjection>();
            services.AddScoped<ReserveDriverService>();
            services.AddScoped<ReleaseDriverService>();
            services.AddScoped<GoOfflineService>();
            services.AddScoped<GoOnlineService>();
            services.AddScoped<DriverStateReader>();
            services.AddScoped<QueryReservationOutcomeService>();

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
