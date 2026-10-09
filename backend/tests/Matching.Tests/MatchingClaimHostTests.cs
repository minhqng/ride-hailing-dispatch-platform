using System.Net;
using Matching.Application;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;

namespace Matching.Tests;

// U1 production composition proofs against the REAL Matching host: the local
// claim/uncertainty/recovery primitive resolves only when the Matching
// database is configured, with no new HTTP routes, no transport credentials,
// and no background worker that begins remote actions.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingClaimHostTests
{
    private readonly MatchingPostgresFixture _pg;

    public MatchingClaimHostTests(MatchingPostgresFixture pg)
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
    public void ClaimService_Resolves_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        var claim = scope.ServiceProvider.GetRequiredService<MatchingAttemptClaimService>();
        Assert.NotNull(claim);
        // Existing graph still resolves.
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<MatchingRoundService>());
        Assert.IsType<CandidateDiscoveryAdapter>(
            scope.ServiceProvider.GetRequiredService<ICandidateDiscoverySource>());
        Assert.Same(TimeProvider.System, scope.ServiceProvider.GetRequiredService<TimeProvider>());
    }

    [Fact]
    public void ClaimService_DoesNotResolve_WithoutDbConfig()
    {
        using var factory = new WebApplicationFactory<Program>();
        using var scope = factory.Services.CreateScope();
        Assert.Throws<InvalidOperationException>(() =>
            scope.ServiceProvider.GetRequiredService<MatchingAttemptClaimService>());
    }

    [Fact]
    public async Task Ready_Still200_WithDbConfig_NoAutoMigrationNewTables()
    {
        // Host boot still performs no auto-migration (U1 adds no auto-migrate).
        var dbName = "u1noautomig" + Guid.NewGuid().ToString("N")[..12];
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
            Assert.NotNull(scope.ServiceProvider.GetRequiredService<MatchingAttemptClaimService>());
        }

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();
        await using var check = new NpgsqlCommand(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name IN ('matching_rounds','matching_attempts')",
            probe);
        Assert.Equal(0L, await check.ExecuteScalarAsync());
    }
}
