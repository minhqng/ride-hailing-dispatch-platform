using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

// Failure-semantics proofs (W6 §20, §22, §23): real DB outage degrades
// without fabricating conflicts, ambiguous-commit recovery converges via
// same-R replay, and post-commit projection failure never undoes an
// authoritative success.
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
        // Simulates the ambiguous window "Driver committed but the caller
        // never observed success": a reservation is durable outside the
        // caller's view. Retry of the SAME (D,T,R,expectedVersion) must
        // inspect the authoritative row and converge to ReplaySuccess with
        // no second increment — never a new reservation or a conflict.
        var options = _pg.PgOptions();
        const string driverId = "W6-FAIL-AMBIG";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();

        // The "lost" commit, applied out-of-band (what the caller could not
        // observe). Same write the service would have performed.
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE drivers SET status = 'RESERVED', reservation_id = {0}, " +
                "reserved_trip_id = {1}, version = 1, updated_at = now() " +
                "WHERE driver_id = {2}", reservationId, tripId, driverId);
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
        // Redis/projection failure after a confirmed DB commit must NEVER
        // undo the reservation, convert Reserved to conflict, or claim the
        // driver remains AVAILABLE.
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

