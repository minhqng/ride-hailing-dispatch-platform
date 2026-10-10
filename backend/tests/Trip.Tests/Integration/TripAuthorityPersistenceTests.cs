using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Tests.Domain;
using Xunit;

namespace Trip.Tests.Integration;

// Slice-1 PostgreSQL proofs over the real migration chain (W3 -> W4):
// fresh container, all migrations applied, aggregate roundtrips exactly,
// legacy W3 rows fail closed, unknown persisted states fail closed.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripAuthorityPersistenceTests
{
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public TripAuthorityPersistenceTests(TripPostgresFixture fixture)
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
    public async Task Slice1_ColumnsExist_AfterMigratingChain()
    {
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();

        var columns = await db.Database.SqlQueryRaw<string>(
            """
            SELECT column_name FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'trips'
            """).ToListAsync();

        Assert.Contains("pickup_latitude", columns);
        Assert.Contains("pickup_longitude", columns);
        Assert.Contains("dropoff_latitude", columns);
        Assert.Contains("dropoff_longitude", columns);
        Assert.Contains("fare_amount_minor", columns);
        Assert.Contains("fare_currency", columns);
        Assert.Contains("fare_price_version", columns);
        Assert.Contains("fare_frozen_at", columns);
    }

    [Fact]
    public async Task AuthorityTrip_Roundtrips_WithExactValues()
    {
        var tripId = Guid.Parse("a1a1a1a1-1111-4111-8111-111111111111");
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var repository = new TripRepository(db);

        await repository.AddAsync(NewAuthorityTrip(tripId, "rider-w4-rt"));
        db.ChangeTracker.Clear();

        var loaded = await repository.GetAsync(tripId);

        Assert.NotNull(loaded);
        Assert.Equal(tripId, loaded.TripId);
        Assert.Equal("rider-w4-rt", loaded.RiderId);
        Assert.Equal(TripState.Matching, loaded.State);
        Assert.Equal(0, loaded.MatchingRound);
        Assert.Equal(1, loaded.Version);
        Assert.Equal(10.772, loaded.Pickup.Latitude);
        Assert.Equal(106.698, loaded.Pickup.Longitude);
        Assert.Equal(10.818, loaded.Dropoff.Latitude);
        Assert.Equal(106.652, loaded.Dropoff.Longitude);
        Assert.Equal(185000, loaded.Fare.AmountMinor);
        Assert.Equal("VND", loaded.Fare.Currency);
        Assert.Equal("v1", loaded.Fare.PriceVersion);
        Assert.Equal(CreatedAt, loaded.Fare.FrozenAt);
        Assert.Equal(CreatedAt, loaded.CreatedAt);
        Assert.Equal(CreatedAt, loaded.UpdatedAt);
    }

    [Fact]
    public async Task MutatedTrip_PersistsNewVersion_AndRehydratesExactly()
    {
        var tripId = Guid.Parse("a2a2a2a2-2222-4222-8222-222222222222");
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var repository = new TripRepository(db);

        await repository.AddAsync(NewAuthorityTrip(tripId, "rider-w4-mut"));
        db.ChangeTracker.Clear();

        var trip = await repository.GetAsync(tripId);
        Assert.NotNull(trip);
        var advancedAt = new DateTime(2026, 9, 30, 8, 10, 0, DateTimeKind.Utc);
        TripTestTransitions.TransitionTo(trip, TripState.DriverReserved, advancedAt);
        await repository.SaveAsync(trip);
        db.ChangeTracker.Clear();

        var reloaded = await repository.GetAsync(tripId);
        Assert.NotNull(reloaded);
        Assert.Equal(TripState.DriverReserved, reloaded.State);
        Assert.Equal(2, reloaded.Version);
        Assert.Equal(advancedAt, reloaded.UpdatedAt);
        Assert.Equal(185000, reloaded.Fare.AmountMinor);
    }

    [Fact]
    public async Task LegacyW3Row_FailsClosed_OnRehydration()
    {
        var tripId = Guid.Parse("a3a3a3a3-3333-4333-8333-333333333333");
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();

        // A genuine W3 mechanical row: no Slice-1 authority fields.
        db.Trips.Add(TripRecord.Create(tripId, "rider-w3-legacy", "MATCHING", CreatedAt));
        await db.SaveChangesAsync();
        db.ChangeTracker.Clear();

        var repository = new TripRepository(db);

        var ex = await Assert.ThrowsAsync<TripDataException>(() => repository.GetAsync(tripId));
        Assert.Contains("legacy W3 mechanical row", ex.Message);
    }

    [Fact]
    public async Task UnknownPersistedState_FailsClosed()
    {
        var tripId = Guid.Parse("a4a4a4a4-4444-4444-8444-444444444444");
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var repository = new TripRepository(db);

        await repository.AddAsync(NewAuthorityTrip(tripId, "rider-w4-unk"));
        await db.Database.ExecuteSqlRawAsync(
            "UPDATE trips SET state = 'WARP_SPEED' WHERE trip_id = {0}", tripId);
        db.ChangeTracker.Clear();

        var ex = await Assert.ThrowsAsync<TripDataException>(() => repository.GetAsync(tripId));
        Assert.Contains("unknown persisted state", ex.Message);
    }
}
