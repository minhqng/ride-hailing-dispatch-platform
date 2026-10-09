using System.Net;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;

namespace Driver.Tests;

// Production composition proofs against the REAL Driver host: with a valid
// DriverDatabase connection string the W6 reservation graph resolves
// (service + clock + deferred projection), readiness is healthy, and startup
// performs no auto-migration. Configuration only via factory settings — no
// process-global environment mutation.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverHostTests
{
    private readonly DriverPostgresFixture _pg;

    public DriverHostTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private static WebApplicationFactory<Program> FactoryWith(string connectionString)
    {
        var factory = new WebApplicationFactory<Program>();
        return factory.WithWebHostBuilder(b =>
            b.UseSetting("ConnectionStrings:DriverDatabase", connectionString));
    }

    [Fact]
    public async Task Ready_Returns200_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        var response = await factory.CreateClient().GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public void ReservationGraph_Resolves_WithDbConfig()
    {
        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        var service = scope.ServiceProvider.GetRequiredService<ReserveDriverService>();
        Assert.NotNull(service);
        var clock = scope.ServiceProvider.GetRequiredService<TimeProvider>();
        Assert.Same(TimeProvider.System, clock);
        var projection = scope.ServiceProvider.GetRequiredService<IDriverReservationProjection>();
        Assert.IsType<DeferredDriverReservationProjection>(projection);
    }

    [Fact]
    public async Task HostBoot_PerformsNoAutoMigration()
    {
        // Fresh database the host never migrates: boot the REAL host against
        // it, then prove the schema is still absent. Production schema
        // application stays a deployment/test responsibility.
        var dbName = "w6noautomig" + Guid.NewGuid().ToString("N")[..12];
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
            Assert.NotNull(scope.ServiceProvider.GetRequiredService<ReserveDriverService>());
        }

        await using var probe = new NpgsqlConnection(cs);
        await probe.OpenAsync();
        await using var check = new NpgsqlCommand(
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'drivers'",
            probe);
        Assert.Equal(0L, await check.ExecuteScalarAsync());
    }

    [Fact]
    public async Task HostResolvedService_ReservesEndToEnd()
    {
        // The host-resolved service (not a manually constructed one) drives
        // a real reservation: proves the W5 failure mode (service only
        // tests can instantiate) is not repeated.
        var options = new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql(_pg.ConnectionString)
            .Options;
        await DriverSeed.SeedAvailableAsync(options, "W6-HOST-E2E", 0);

        using var factory = FactoryWith(_pg.ConnectionString);
        using var scope = factory.Services.CreateScope();
        var service = scope.ServiceProvider.GetRequiredService<ReserveDriverService>();

        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var outcome = await service.ReserveAsync(
            new ReserveDriverRequest("W6-HOST-E2E", tripId, reservationId, 0));
        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        Assert.Equal(1, reserved.Version);

        var row = await DriverSeed.LoadAsync(options, "W6-HOST-E2E");
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(reservationId, row.ReservationId);
    }
}

