using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

// Real-PostgreSQL decision-matrix proofs for the W6 primitive (B-W06-01…
// B-W06-03, §10 precedence, §7 single-increment, §21 stale-Redis rule).
// The final authoritative DB row is the oracle in every case.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReserveDriverServiceTests
{
    private readonly DriverPostgresFixture _pg;

    public ReserveDriverServiceTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    [Fact]
    public async Task AvailableMatchingVersion_Reserves_AndIncrementsExactlyOnce()
    {
        var options = PgOptions();
        const string driverId = "W6-SVC-D1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 7);

        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var svc = DriverBuilders.Service(options);

        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, tripId, reservationId, 7));

        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        Assert.Equal(8, reserved.Version);
        Assert.Equal(ReservationProjectionResult.Deferred, reserved.Projection.Result);

        // Oracle: persisted row carries R, T, RESERVED, v+1 — coherent with
        // the single domain transition (no double increment).
        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(8, row.Version);
        Assert.Equal(reservationId, row.ReservationId);
        Assert.Equal(tripId, row.ReservedTripId);
    }

    [Fact]
    public async Task SameReservationSameTrip_ReplaysWithoutSecondWrite()
    {
        var options = PgOptions();
        const string driverId = "W6-SVC-D2";
        await DriverSeed.SeedAvailableAsync(options, driverId, 3);

        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var svc = DriverBuilders.Service(options);

        var first = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, tripId, reservationId, 3));
        Assert.IsType<ReserveDriverOutcome.Reserved>(first);

        // Retry carries the ORIGINAL observed version (3), not the new one.
        var second = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, tripId, reservationId, 3));
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(second);
        Assert.Equal(4, replay.Version);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(4, row.Version);
        Assert.Equal(reservationId, row.ReservationId);
        Assert.Equal(tripId, row.ReservedTripId);
    }

    [Fact]
    public async Task SameReservationContradictoryTrip_NeverReplaySuccess()
    {
        var options = PgOptions();
        const string driverId = "W6-SVC-D3";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var reservationId = Guid.NewGuid();
        var svc = DriverBuilders.Service(options);

        var first = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), reservationId, 0));
        Assert.IsType<ReserveDriverOutcome.Reserved>(first);

        var second = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), reservationId, 0));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(second);
        Assert.Equal("contradictory-trip-binding", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(1, row.Version);
        Assert.Equal(reservationId, row.ReservationId);
    }

    [Fact]
    public async Task DifferentReservation_NeverSteals_RegardlessOfVersion()
    {
        var options = PgOptions();
        const string driverId = "W6-SVC-D4";
        await DriverSeed.SeedAvailableAsync(options, driverId, 5);

        var svc = DriverBuilders.Service(options);
        var first = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), 5));
        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(first);

        // Attacker presents the CURRENT version (6) with a new R: still conflict.
        var attacker = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), 6));
        var conflict = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(attacker);
        Assert.Equal("different-reservation", conflict.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(reserved.ReservationId, row.ReservationId);
        Assert.Equal(6, row.Version);
    }

    [Fact]
    public async Task StaleExpectedVersion_ConflictsWithoutMutation()
    {
        var options = PgOptions();
        const string driverId = "W6-SVC-D5";
        await DriverSeed.SeedAvailableAsync(options, driverId, 9);

        var svc = DriverBuilders.Service(options);
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), 8));

        var conflict = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome);
        Assert.Equal("version-conflict", conflict.Reason);
        Assert.Equal(8, conflict.ExpectedVersion);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(9, row.Version);
        Assert.Null(row.ReservationId);
    }

    [Theory]
    [InlineData("OFFLINE")]
    [InlineData("ON_TRIP")]
    public async Task NonReservableStatus_RejectsWithoutMutation(string status)
    {
        var options = PgOptions();
        var driverId = "W6-SVC-D6-" + status;
        await DriverSeed.SeedAsync(options, DriverRecord.Create(
            driverId, status, 2, null, null, DriverBuilders.T0.UtcDateTime));

        var svc = DriverBuilders.Service(options);
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), 2));

        var unavailable = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome);
        Assert.Equal("not-available:" + status, unavailable.Reason);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(status, row.Status);
        Assert.Equal(2, row.Version);
    }

    [Fact]
    public async Task MissingDriver_PersistsDefinitiveRejection()
    {
        var options = PgOptions();
        var svc = DriverBuilders.Service(options);
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve("W6-SVC-MISSING", Guid.NewGuid(), Guid.NewGuid(), 0));
        Assert.Equal("not-found", Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome).Reason);
    }

    [Fact]
    public async Task CallerCancellation_PropagatesOCE()
    {
        var options = PgOptions();
        var svc = DriverBuilders.Service(options);
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            svc.ReserveAsync(
                DriverBuilders.Reserve("W6-SVC-CANCEL", Guid.NewGuid(), Guid.NewGuid(), 0),
                cts.Token));
    }

    [Fact]
    public async Task CorruptReservedShape_StaysLoud()
    {
        // A RESERVED row without identity is a defect the CHECK normally
        // prevents. To prove the service layer also fails loudly (never a
        // silent conflict/success) this probe temporarily drops the CHECK,
        // inserts the corrupt row, and restores the constraint afterwards.
        // The collection is xUnit-serialized so no other test observes the
        // window.
        var options = PgOptions();
        const string driverId = "W6-SVC-CORRUPT";
        const string checkName = "\"CK_drivers_reserved_requires_identity\"";
        const string checkDefinition =
            "status <> 'RESERVED' OR (reservation_id IS NOT NULL AND reserved_trip_id IS NOT NULL)";
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.ExecuteSqlRawAsync(
                $"ALTER TABLE drivers DROP CONSTRAINT {checkName}");
        }

        try
        {
            await DriverSeed.SeedAsync(options, DriverRecord.Create(
                driverId, DriverRowStatuses.Reserved, 1, null, null,
                DriverBuilders.T0.UtcDateTime));

            var svc = DriverBuilders.Service(options);
            await Assert.ThrowsAsync<InvalidOperationException>(() =>
                svc.ReserveAsync(
                    DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), 1)));
        }
        finally
        {
            await using var db = new DriverDbContext(options);
            await db.Database.ExecuteSqlRawAsync(
                $"DELETE FROM drivers WHERE driver_id = '{driverId}'");
            await db.Database.ExecuteSqlRawAsync(
                $"ALTER TABLE drivers ADD CONSTRAINT {checkName} CHECK ({checkDefinition})");
        }
    }
}

