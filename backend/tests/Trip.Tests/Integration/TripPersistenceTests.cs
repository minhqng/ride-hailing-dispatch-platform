using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Proves the complete W3 persistence chain against real PostgreSQL:
// fresh container -> current migrations apply from empty state ->
// minimal Trip record roundtrips with exact values.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripPersistenceTests
{
    private static readonly Guid TripId = Guid.Parse("11111111-1111-1111-1111-111111111111");
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public TripPersistenceTests(TripPostgresFixture fixture)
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

    [Fact]
    public async Task Migrations_ApplyCleanlyToEmptyDatabase()
    {
        await using var db = CreateDbContext();

        // Real migrations, not EnsureCreated: this fails when the migration
        // cannot apply or the model/provider mapping is invalid.
        await db.Database.MigrateAsync();

        var tableExists = await db.Database.SqlQueryRaw<int>(
            "SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'trips'")
            .AnyAsync();

        Assert.True(tableExists);
    }

    [Fact]
    public async Task TripRecord_Roundtrips_WithExactValues()
    {
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();

        db.Trips.Add(TripRecord.Create(TripId, "rider-w3-001", "MATCHING", CreatedAt));
        await db.SaveChangesAsync();
        db.ChangeTracker.Clear();

        var loaded = await db.Trips.SingleAsync(t => t.TripId == TripId);

        Assert.Equal("rider-w3-001", loaded.RiderId);
        Assert.Equal("MATCHING", loaded.State);
        Assert.Equal(0, loaded.MatchingRound);
        Assert.Equal(0, loaded.Version);
        Assert.Equal(CreatedAt, loaded.CreatedAt);
        Assert.Equal(CreatedAt, loaded.UpdatedAt);
    }

    [Fact]
    public void TripModel_OwnsOnlyTripObjects()
    {
        using var db = CreateDbContext();

        // Service-isolation property: the Trip context must never map a
        // Driver / Matching / Payment table. Saga and outbox are Trip-owned.
        // Slice 2 adds the Trip-owned ride_create_keys idempotency table.
        var tables = db.Model.GetEntityTypes()
            .Select(e => e.GetTableName())
            .OfType<string>()
            .Distinct(StringComparer.Ordinal)
            .OrderBy(t => t, StringComparer.Ordinal)
            .ToList();

        Assert.Equal(["cash_collections", "ride_create_keys", "rider_memberships", "sandbox_payment_sessions", "scheduled_rides", "trip_chat_messages", "trip_chat_reads", "trip_cleanup_intents", "trip_driver_operations", "trip_message_receipts", "trip_outbox", "trip_pickup_challenges", "trip_quotes", "trip_ratings", "trip_replacement_admissions", "trip_sagas", "trips"], tables);
    }
}
