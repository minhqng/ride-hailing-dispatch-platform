using System.Net;
using Matching.Application;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;

namespace Matching.Tests;

// Production composition proofs (REPAIR-02) against the REAL Program host:
// with a valid MatchingDatabase connection string the durable graph resolves
// (service + discovery seam + clock), readiness is healthy, and startup
// performs no auto-migration. Configuration only via factory settings — no
// process-global environment mutation.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingHostTests
{
    private readonly MatchingPostgresFixture _pg;

    public MatchingHostTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private WebApplicationFactory<Program> FactoryWith(string connectionString)
    {
        var factory = new WebApplicationFactory<Program>();
        return factory.WithWebHostBuilder(b =>
            b.UseSetting("ConnectionStrings:MatchingDatabase", connectionString));
    }

    [Fact]
    public async Task Ready_Returns200_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        var response = await factory.CreateClient().GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public void DurableGraph_Resolves_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        var service = scope.ServiceProvider.GetRequiredService<MatchingRoundService>();
        Assert.NotNull(service);
        var discovery = scope.ServiceProvider.GetRequiredService<ICandidateDiscoverySource>();
        Assert.IsType<CandidateDiscoveryAdapter>(discovery);
        var clock = scope.ServiceProvider.GetRequiredService<TimeProvider>();
        Assert.Same(TimeProvider.System, clock);
    }

    [Theory]
    [InlineData("", "required")]
    [InlineData("not-an-absolute-uri", "absolute")]
    [InlineData("http://trip-authority.test/", "HTTPS")]
    public void Replacement_mode_rejects_invalid_trip_authority_configuration(
        string baseUrl, string expected)
    {
        using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Production");
            b.UseSetting("ConnectionStrings:MatchingDatabase", _pg.ConnectionString);
            b.UseSetting("Matching:ReplacementAuthority:Enabled", "true");
            b.UseSetting("TripReplacementAuthority:BaseUrl", baseUrl);
            b.UseSetting("TripReplacementAuthority:BearerToken", "test-token");
            b.UseSetting("DriverReservationAuthority:BaseUrl", "https://driver-authority.test/");
            b.UseSetting("DriverReservationAuthority:BearerToken", "test-token");
        });

        var error = Assert.Throws<InvalidOperationException>(() => factory.CreateClient());
        Assert.Contains(expected, error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task HostBoot_PerformsNoAutoMigration()
    {
        // Fresh database the host never migrates: boot the REAL host against
        // it, then prove the schema is still absent. Production schema
        // application stays a deployment/test responsibility.
        var dbName = "slice2noautomig" + Guid.NewGuid().ToString("N")[..12];
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{dbName}\"", admin);
            await cmd.ExecuteNonQueryAsync();
        }

        var cs = new NpgsqlConnectionStringBuilder(_pg.ConnectionString) { Database = dbName }.ConnectionString;
        using (var factory = FactoryWith(cs))
        {
            var ready = await factory.CreateClient().GetAsync("/health/ready");
            Assert.Equal(HttpStatusCode.OK, ready.StatusCode);
            using var scope = factory.Services.CreateScope();
            Assert.NotNull(scope.ServiceProvider.GetRequiredService<MatchingRoundService>());
        }

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();
        await using var check = new NpgsqlCommand(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name IN ('matching_rounds','matching_attempts')",
            probe);
        Assert.Equal(0L, await check.ExecuteScalarAsync());
    }
}
