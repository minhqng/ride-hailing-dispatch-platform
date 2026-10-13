using Driver.Infrastructure;
using Driver.Tests.TestAuth;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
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

    public DriverApiFactory(IConnectionMultiplexer mux)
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
