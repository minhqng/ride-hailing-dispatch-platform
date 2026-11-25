using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Tests.Integration;

namespace Trip.Tests.Reliability;

// W13/W14 one-active-Trip and assignment authority: the partial unique index
// rejects a second active Trip for one Rider, and a stale writer carrying a
// different reservation can never overwrite the committed assignment.
[Collection(TripDatabaseCollection.Name)]
public sealed class AssignmentConflictReliabilityTests(TripPostgresFixture fixture)
{
    private static readonly DateTime Now = new(2026, 11, 25, 9, 0, 0, DateTimeKind.Utc);
    private const string DriverA = "driver-reliability-conflict-a";
    private const string DriverB = "driver-reliability-conflict-b";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-3333-4333-8333-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-4444-4444-8444-bbbbbbbbbbbb");

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    [Fact]
    public async Task Second_active_trip_and_stale_different_reservation_cannot_overwrite_assignment()
    {
        var riderId = "rider-reliability-" + Guid.NewGuid().ToString("N");
        var first = NewTrip(riderId);

        await using (var db = new TripDbContext(Options))
        {
            await db.Database.MigrateAsync();
            await new TripRepository(db).AddAsync(first);
        }

        // Repository conflict path: the one-active-Rider index is final
        // authority; the loser's claim and Trip roll back together.
        var second = NewTrip(riderId);
        await using (var db = new TripDbContext(Options))
        {
            var repository = new TripRepository(db);
            await Assert.ThrowsAsync<ActiveRiderConflictException>(() =>
                repository.TryCreateWithClaimAsync(second, "second-active-trip", "fp-second-active",
                    Now.AddMinutes(1), stageMatchingAdmission: true));
            Assert.Null(await repository.FindClaimAsync(riderId, "second-active-trip"));
        }

        await using (var db = new TripDbContext(Options))
            Assert.Equal(first.TripId, await new TripRepository(db).FindActiveTripIdAsync(riderId));

        // Domain conflict path plus repository stale-writer path: two writers
        // load the same revision; the committed different reservation wins and
        // the stale writer cannot replace it.
        await using var contextA = new TripDbContext(Options);
        await using var contextB = new TripDbContext(Options);
        var repositoryA = new TripRepository(contextA);
        var repositoryB = new TripRepository(contextB);
        var writerA = (await repositoryA.GetAsync(first.TripId))!;
        var writerB = (await repositoryB.GetAsync(first.TripId))!;

        Assert.True(writerA.RecordDriverReservation(DriverA, ResA, 0, Now.AddMinutes(2)));
        // A different reservation is rejected even before persistence.
        Assert.Throws<InvalidOperationException>(() =>
            writerA.RecordDriverReservation(DriverB, ResB, 0, Now.AddMinutes(3)));
        await repositoryA.SaveAsync(writerA);

        Assert.True(writerB.RecordDriverReservation(DriverB, ResB, 0, Now.AddMinutes(4)));
        await Assert.ThrowsAsync<TripConcurrencyConflictException>(() =>
            repositoryB.SaveAsync(writerB));

        await using (var verify = new TripDbContext(Options))
        {
            var committed = (await new TripRepository(verify).GetAsync(first.TripId))!;
            Assert.Equal(TripState.DriverReserved, committed.State);
            Assert.Equal(DriverA, committed.AssignedDriverId);
            Assert.Equal(ResA, committed.ReservationId);
            Assert.Equal(2, committed.Version);
        }

        await using (var verify = new TripDbContext(Options))
            Assert.Equal(first.TripId, await new TripRepository(verify).FindActiveTripIdAsync(riderId));
    }

    private static Trip.Domain.Trip NewTrip(string riderId) =>
        Trip.Domain.Trip.Create(Guid.NewGuid(), riderId,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);
}
