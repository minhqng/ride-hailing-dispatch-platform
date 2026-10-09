using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

// Real-PostgreSQL history-identity proofs (§§6–14): history tracks the
// FIRST successful reserve, historical R never resurrects, same R on a
// different driver is fenced by the history PK, and coherence contradictions
// stay loud.
[Collection(DriverPostgresCollection.Name)]
public sealed class ReservationHistoryTests
{
    private readonly DriverPostgresFixture _pg;

    public ReservationHistoryTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private Microsoft.EntityFrameworkCore.DbContextOptions<DriverDbContext> PgOptions() =>
        _pg.PgOptions();

    [Fact]
    public async Task SuccessfulReserve_InsertsHistoryAtomically()
    {
        var options = PgOptions();
        const string driverId = "W7-HIST-D1";
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);

        var t = Guid.NewGuid();
        var r = Guid.NewGuid();
        var svc = DriverBuilders.Service(options);
        var outcome = await svc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0));
        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        Assert.Equal(1, reserved.Version);

        var history = await DriverSeed.LoadHistoryAsync(options, r);
        Assert.NotNull(history);
        Assert.Equal(driverId, history.DriverId);
        Assert.Equal(t, history.TripId);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);
        Assert.Equal(1, history.VersionAtReserve);

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(history.VersionAtReserve, row.Version);
    }

    [Fact]
    public async Task HistoricallyReleasedReservation_NeverResurrects()
    {
        // D RESERVED(R1,T1) → release → AVAILABLE. A fresh reserve reusing
        // R1 — even with the CURRENT version — is already-consumed, never a
        // new reservation. expectedVersion alone must not resurrect.
        var options = PgOptions();
        const string driverId = "W7-HIST-D2";
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r1, t1);

        var release = DriverBuilders.ReleaseService(options);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(driverId, t1, r1)));

        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.Equal(1, row.Version);

        var reserve = DriverBuilders.Service(options);
        var outcome = await reserve.ReserveAsync(
            DriverBuilders.Reserve(driverId, t1, r1, 1));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(outcome);
        Assert.Equal("already-consumed", conflict.Reason);

        var after = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(after);
        Assert.Equal(DriverRowStatuses.Available, after.Status);
        Assert.Equal(1, after.Version);
        Assert.Null(after.ReservationId);
    }

    [Fact]
    public async Task SameReservationOnDifferentDriver_FencedByHistory()
    {
        // D1 once used R; D1 is AVAILABLE again. D2 must never acquire R —
        // even though D1 no longer carries R in its current row.
        var options = PgOptions();
        const string d1 = "W7-HIST-D3A";
        const string d2 = "W7-HIST-D3B";
        var r = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        await DriverSeed.SeedAvailableAsync(options, d1, 0);
        await DriverSeed.SeedAvailableAsync(options, d2, 0);

        var reserve = DriverBuilders.Service(options);
        Assert.IsType<ReserveDriverOutcome.Reserved>(
            await reserve.ReserveAsync(DriverBuilders.Reserve(d1, t1, r, 0)));

        var release = DriverBuilders.ReleaseService(options);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(d1, t1, r)));

        var attempt = await reserve.ReserveAsync(
            DriverBuilders.Reserve(d2, Guid.NewGuid(), r, 0));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(attempt);
        Assert.Equal("reservation-identity-unique", conflict.Reason);

        var row2 = await DriverSeed.LoadAsync(options, d2);
        Assert.NotNull(row2);
        Assert.Equal(DriverRowStatuses.Available, row2.Status);
        Assert.Equal(0, row2.Version);
    }

    [Fact]
    public async Task SameReservationContradictoryTrip_NeverReplay()
    {
        var options = PgOptions();
        const string driverId = "W7-HIST-D4";
        var r = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, Guid.NewGuid());

        var release = DriverBuilders.ReleaseService(options);
        var row = await DriverSeed.LoadAsync(options, driverId);
        Assert.NotNull(row);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(
                DriverBuilders.Release(driverId, row.ReservedTripId!.Value, r)));

        var reserve = DriverBuilders.Service(options);
        var outcome = await reserve.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), r, 1));
        var conflict = Assert.IsType<ReserveDriverOutcome.DifferentReservationConflict>(outcome);
        Assert.Equal("contradictory-trip-binding", conflict.Reason);
    }

    [Fact]
    public async Task ReserveWithoutHistoryForCurrentReservation_StaysLoud()
    {
        // Current RESERVED(R,T) with MISSING history: contradictory durable
        // truth. A same-R replay must fail loudly, never fabricate success.
        var options = PgOptions();
        const string driverId = "W7-HIST-D5";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE drivers SET status = 'RESERVED', reservation_id = {0}, " +
                "reserved_trip_id = {1}, version = 1, updated_at = now() " +
                "WHERE driver_id = {2}", r, t, driverId);
        }

        var svc = DriverBuilders.Service(options);
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            svc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 0)));
    }

    [Fact]
    public async Task ActiveHistoryWithAvailableRow_StaysLoud()
    {
        // History R active for (D,T) while the driver row is AVAILABLE: a
        // fresh reserve of the same (D,T,R) must fail loudly rather than
        // double-record or silently succeed.
        var options = PgOptions();
        const string driverId = "W7-HIST-D6";
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driverId, 0, r, t);
        await using (var db = new DriverDbContext(options))
        {
            await db.Database.ExecuteSqlRawAsync(
                "UPDATE drivers SET status = 'AVAILABLE', reservation_id = NULL, " +
                "reserved_trip_id = NULL, version = 1, updated_at = now() " +
                "WHERE driver_id = {0}", driverId);
        }

        var svc = DriverBuilders.Service(options);
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            svc.ReserveAsync(DriverBuilders.Reserve(driverId, t, r, 1)));
    }
}
