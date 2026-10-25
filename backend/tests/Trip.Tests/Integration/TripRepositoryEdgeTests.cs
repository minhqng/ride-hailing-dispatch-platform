using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Focused Slice-1 repository edge proofs on real PostgreSQL:
// same-instance sequential saves, missing-row contracts.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripRepositoryEdgeTests
{
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public TripRepositoryEdgeTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    private TripDbContext CreateDbContext()
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString)
            .Options;
        return new TripDbContext(options);
    }

    private static Trip.Domain.Trip NewAuthorityTrip(Guid tripId, string riderId) =>
        Trip.Domain.Trip.Create(
            tripId,
            riderId,
            new GeoPoint(10.772, 106.698),
            new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", CreatedAt),
            CreatedAt);

    [Fact]
    public async Task SameInstance_SaveMutateSave_SucceedsTwice()
    {
        var tripId = Guid.Parse("a5a5a5a5-5555-4555-8555-555555555555");
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        if (await new TripRepository(db).GetAsync(tripId) is not null)
        {
            await db.Sagas.Where(x => x.TripId == tripId).ExecuteDeleteAsync();
            await db.CleanupIntents.Where(x => x.TripId == tripId).ExecuteDeleteAsync();
            await db.Outbox.Where(x => x.AggregateId == tripId).ExecuteDeleteAsync();
            await db.MessageReceipts.Where(x => x.TripId == tripId).ExecuteDeleteAsync();
            await db.RideCreateKeys.Where(x => x.TripId == tripId).ExecuteDeleteAsync();
            await db.Database.ExecuteSqlRawAsync(
                "DELETE FROM trips WHERE trip_id = {0}", tripId);
            db.ChangeTracker.Clear();
        }

        var repository = new TripRepository(db);

        // Same aggregate instance throughout: no reload between saves. This is
        // the direct proof for MarkPersisted: after the first save the writer's
        // base must advance, otherwise the second save would look stale.
        var trip = NewAuthorityTrip(tripId, "rider-w4-seq");
        await repository.AddAsync(trip);

        var driverId = "driver-w4-seq";
        var reservationId = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driverId, reservationId, trip.MatchingRound,
            CreatedAt.AddMinutes(10)));
        await repository.SaveAsync(trip);

        Assert.True(trip.RecordDriverAccepted(driverId, reservationId, trip.MatchingRound,
            CreatedAt.AddMinutes(11)));
        await repository.SaveAsync(trip);

        db.ChangeTracker.Clear();

        var reloaded = await repository.GetAsync(tripId);
        Assert.NotNull(reloaded);
        Assert.Equal(TripState.DriverAccepted, reloaded.State);
        Assert.Equal(3, reloaded.Version);
        Assert.Equal(CreatedAt.AddMinutes(11), reloaded.UpdatedAt);
        Assert.Equal(185000, reloaded.Fare.AmountMinor);
    }

    [Fact]
    public async Task SaveAsync_MissingTrip_ThrowsTripNotFound()
    {
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var repository = new TripRepository(db);

        var missing = NewAuthorityTrip(Guid.NewGuid(), "rider-w4-ghost");

        var ex = await Assert.ThrowsAsync<TripNotFoundException>(
            () => repository.SaveAsync(missing));
        Assert.Equal(missing.TripId, ex.TripId);
    }

    [Fact]
    public async Task GetAsync_MissingTrip_ReturnsNull()
    {
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var repository = new TripRepository(db);

        Assert.Null(await repository.GetAsync(Guid.NewGuid()));
    }
}
