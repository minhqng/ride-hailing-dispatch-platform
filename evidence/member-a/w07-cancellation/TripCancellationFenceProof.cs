extern alias TripSvc;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;
using TA = TripSvc::Trip.Application;
using TD = TripSvc::Trip.Domain;
using TP = TripSvc::Trip.Infrastructure.Persistence;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class TripCancellationFenceProof(DriverPostgresFixture driverFixture)
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Cancelled_Trip_exact_cleanup_cannot_release_a_later_Driver_reservation(bool lateEvidence)
    {
        await using var postgres = new PostgreSqlBuilder("postgres:18.6")
            .WithDatabase("trip_db").Build();
        await postgres.StartAsync();
        var tripOptions = new DbContextOptionsBuilder<TP.TripDbContext>().UseNpgsql(postgres.GetConnectionString()).Options;
        await using var tripDb = new TP.TripDbContext(tripOptions);
        await tripDb.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = TD.Trip.Create(Guid.NewGuid(), "rider-proof", new TD.GeoPoint(10, 106),
            new TD.GeoPoint(11, 106), new TD.FareSnapshot(10000, "VND", "v1", now), now);
        await new TP.TripRepository(tripDb).AddAsync(trip);
        var driverId = "combined-" + Guid.NewGuid().ToString("N");
        var driverOptions = driverFixture.PgOptions();
        await DriverSeed.SeedAvailableAsync(driverOptions, driverId, 0);
        var first = Guid.NewGuid();
        var reserve = DriverBuilders.Service(driverOptions);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await reserve.ReserveAsync(new(driverId, trip.TripId, first, 0)));
        var assign = new TA.RecordDriverReservationHandler(tripOptions);
        var cancel = new TA.CancelTripHandler(tripOptions);
        if (!lateEvidence)
            Assert.Equal(TA.RecordDriverReservationStatus.Applied,
                (await assign.HandleAsync(new(trip.TripId, driverId, first, 0, 1), now)).Status);
        var current = (await new TP.TripRepository(tripDb).GetAsync(trip.TripId))!;
        Assert.Equal(TA.CancelTripStatus.Cancelled,
            (await cancel.HandleAsync(trip.TripId, trip.RiderId, current.Version)).Status);
        if (lateEvidence)
            Assert.Equal(TA.RecordDriverReservationStatus.CleanupRequired,
                (await assign.HandleAsync(new(trip.TripId, driverId, first, 0, 1), now)).Status);
        var obligation = await tripDb.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId);
        Assert.Equal(first.ToString("D"), obligation.Identity);
        var release = DriverBuilders.ReleaseService(driverOptions);
        Assert.IsType<ReleaseDriverOutcome.Released>(await release.ReleaseAsync(
            new(obligation.DriverId!, obligation.TripId, Guid.Parse(obligation.Identity), "cancelled")));
        var second = Guid.NewGuid();
        var secondTrip = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await reserve.ReserveAsync(new(driverId, secondTrip, second, 2)));
        Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(await release.ReleaseAsync(
            new(obligation.DriverId!, obligation.TripId, Guid.Parse(obligation.Identity), "cancelled")));
        var finalTrip = (await new TP.TripRepository(tripDb).GetAsync(trip.TripId))!;
        var finalDriver = (await DriverSeed.LoadAsync(driverOptions, driverId))!;
        Assert.Equal(TD.TripState.Cancelled, finalTrip.State);
        Assert.Equal(DriverRowStatuses.Reserved, finalDriver.Status);
        Assert.Equal(second, finalDriver.ReservationId);
        Assert.Equal(secondTrip, finalDriver.ReservedTripId);
        Assert.Equal(3, finalDriver.Version);
    }
}
