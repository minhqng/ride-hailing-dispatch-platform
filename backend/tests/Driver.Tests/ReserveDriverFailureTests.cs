using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class ReserveDriverFailureTests
{
    private readonly DriverPostgresFixture _pg;

    public ReserveDriverFailureTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private sealed class ThrowingProjection : IDriverReservationProjection
    {
        public Task<ReservationProjectionOutcome> RefreshAsync(
            string driverId,
            Domain.DriverStatus status,
            int version,
            CancellationToken ct = default) =>
            throw new InvalidOperationException("synthetic projection failure");
    }

    [Fact]
    public async Task DatabaseOutage_ReturnsDependencyUnavailable_NoFabricatedConflict()
    {
        // Unroutable port: client transport failure, no server response at
        // all. Must degrade — never NotAvailable/VersionConflict/NotFound.
        var deadCs = new NpgsqlConnectionStringBuilder(_pg.ConnectionString)
        {
            Port = 1,
        }.ConnectionString;
        var options = new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql(deadCs + ";Timeout=5;Command Timeout=5")
            .Options;
        var svc = DriverBuilders.Service(options);

        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve("W6-FAIL-D1", Guid.NewGuid(), Guid.NewGuid(), 0));
        var unavailable = Assert.IsType<ReserveDriverOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:driver-db-unavailable", unavailable.Reason);
    }

    [Fact]
    public async Task AmbiguousCommit_ThenSameRetry_ConvergesToReplay()
    {
        var options = _pg.PgOptions();
        const string driverId = "W6-FAIL-AMBIG";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();

        await using (var db = new DriverDbContext(options))
        {
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE drivers SET status = 'RESERVED', reservation_id = {0}, " +
                "reserved_trip_id = {1}, version = 1, updated_at = now() " +
                "WHERE driver_id = {2}", reservationId, tripId, driverId);
            await db.Database.ExecuteSqlRawAsync(
                "INSERT INTO driver_reservation_history (reservation_id, driver_id, trip_id, " +
                "reserved_at, released_at, release_reason, version_at_reserve) " +
                "VALUES ({0}, {1}, {2}, now(), NULL, NULL, 1)",
                reservationId, driverId, tripId);
        }

        var svc = DriverBuilders.Service(options);
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, tripId, reservationId, 0));
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(outcome);
        Assert.Equal(1, replay.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(1, row.Version);
        Assert.Equal(reservationId, row.ReservationId);
    }

    [Fact]
    public async Task ProjectionFailure_AfterCommit_KeepsAuthoritativeSuccess()
    {
        var options = _pg.PgOptions();
        const string driverId = "W6-FAIL-PROJ";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var svc = DriverBuilders.Service(options, projection: new ThrowingProjection());
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, tripId, reservationId, 0));

        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        Assert.Equal(1, reserved.Version);
        Assert.Equal(ReservationProjectionResult.Degraded, reserved.Projection.Result);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(reservationId, row.ReservationId);
        Assert.Equal(tripId, row.ReservedTripId);
    }
}

