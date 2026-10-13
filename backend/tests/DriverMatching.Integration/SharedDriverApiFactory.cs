extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Infrastructure;
using DriverMatching.Integration.TestAuth;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using StackExchange.Redis;

namespace DriverMatching.Integration;

// Real Driver production entrypoint bound to the shared Testcontainers Redis.
// Test auth is test-only; production registers no test scheme.
public sealed class SharedDriverApiFactory : WebApplicationFactory<DriverSvc::Program>
{
    private readonly IConnectionMultiplexer _mux;

    public SharedDriverApiFactory(IConnectionMultiplexer mux)
    {
        _mux = mux;
    }

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.ConfigureTestServices(services =>
        {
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
