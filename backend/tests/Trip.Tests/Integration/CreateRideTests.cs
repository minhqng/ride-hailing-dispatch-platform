using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Sequential CreateRide proofs on real PostgreSQL (S1/S2/S4/S6/S7/S8/S9):
// single valid create, same-key replay, same-key conflict, existing active,
// terminal release, lost-response recovery, invalid coordinates.
[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideTests
{
    private static readonly DateTime Now = new(2026, 9, 30, 10, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public CreateRideTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    private TripDbContext CreateDbContext() =>
        new(DbOptions());

    private DbContextOptions<TripDbContext> DbOptions() =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_fixture.ConnectionString).Options;

    // Production handler shape: the committed reader targets the same
    // configured database as the request context (production DI wiring).
    private CreateRideHandler CreateHandler(TripDbContext db) =>
        new(new TripRepository(db), new CommittedRideReader(DbOptions()));

    private static string Rider() => "rider-s2-" + Guid.NewGuid().ToString("N");

    private static string Key() => "key-" + Guid.NewGuid().ToString("N");

    // S1: single valid CreateRide commits Trip + idempotency atomically.
    [Fact]
    public async Task S1_SingleValidCreate_CommitsTripAndClaim()
    {
        var rider = Rider();
        var key = Key();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var result = await handler.HandleAsync(
            rider, key, 10.772, 106.698, 10.818, 106.652, Now);

        Assert.Equal(CreateRideStatus.Created, result.Status);
        Assert.NotNull(result.Trip);
        Assert.NotEqual(Guid.Empty, result.Trip.TripId);
        Assert.Equal(1, result.Trip.Version);
        Assert.Equal("MATCHING", TripStateRules.ToCanonicalName(result.Trip.State));
        Assert.Equal("p1-v1", result.Trip.Fare.PriceVersion);

        db.ChangeTracker.Clear();
        var trips = await db.Trips.CountAsync(r => r.RiderId == rider);
        var claims = await db.RideCreateKeys.CountAsync(r => r.RiderId == rider && r.IdempotencyKey == key);
        Assert.Equal(1, trips);
        Assert.Equal(1, claims);
    }

    // S2: same key + same request sequential retry returns canonical Trip.
    [Fact]
    public async Task S2_SameKeySameRequest_ReplaysCanonicalTrip()
    {
        var rider = Rider();
        var key = Key();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var first = await handler.HandleAsync(rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        db.ChangeTracker.Clear();
        var second = await handler.HandleAsync(rider, key, 10.772, 106.698, 10.818, 106.652, Now.AddMinutes(1));

        Assert.Equal(CreateRideStatus.Created, first.Status);
        Assert.Equal(CreateRideStatus.Replay, second.Status);
        Assert.NotNull(first.Trip);
        Assert.NotNull(second.Trip);
        Assert.Equal(first.Trip.TripId, second.Trip.TripId);
        Assert.Equal(first.Trip.Fare.AmountMinor, second.Trip.Fare.AmountMinor);
        Assert.Equal(first.Trip.Fare.PriceVersion, second.Trip.Fare.PriceVersion);

        db.ChangeTracker.Clear();
        Assert.Equal(1, await db.Trips.CountAsync(r => r.RiderId == rider));
        Assert.Equal(1, await db.RideCreateKeys.CountAsync(r => r.RiderId == rider && r.IdempotencyKey == key));
    }

    // S4: same key + conflicting request is rejected; winner untouched.
    [Fact]
    public async Task S4_SameKeyConflictingRequest_ReturnsConflict()
    {
        var rider = Rider();
        var key = Key();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var first = await handler.HandleAsync(rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        db.ChangeTracker.Clear();
        var second = await handler.HandleAsync(rider, key, 10.775, 106.700, 10.818, 106.652, Now);

        Assert.Equal(CreateRideStatus.Created, first.Status);
        Assert.Equal(CreateRideStatus.IdempotencyConflict, second.Status);
        Assert.NotNull(first.Trip);
        Assert.Equal(first.Trip.TripId, second.ConflictingTripId);

        db.ChangeTracker.Clear();
        Assert.Equal(1, await db.Trips.CountAsync(r => r.RiderId == rider));
        var claim = await db.RideCreateKeys.SingleAsync(r => r.RiderId == rider && r.IdempotencyKey == key);
        Assert.Equal(first.Trip.TripId, claim.TripId);
        var trip = await db.Trips.SingleAsync(r => r.TripId == first.Trip.TripId);
        Assert.Equal(10.772, trip.PickupLatitude);
    }

    // S6: Rider already has active Trip -> different key conflicts.
    [Fact]
    public async Task S6_ExistingActiveTrip_DifferentKey_Conflicts()
    {
        var rider = Rider();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var first = await handler.HandleAsync(rider, Key(), 10.772, 106.698, 10.818, 106.652, Now);
        db.ChangeTracker.Clear();
        var second = await handler.HandleAsync(rider, Key(), 10.780, 106.700, 10.820, 106.660, Now);

        Assert.Equal(CreateRideStatus.Created, first.Status);
        Assert.Equal(CreateRideStatus.ActiveTripConflict, second.Status);
        Assert.NotNull(first.Trip);
        Assert.Equal(first.Trip.TripId, second.ConflictingTripId);

        db.ChangeTracker.Clear();
        Assert.Equal(1, await db.Trips.CountAsync(r => r.RiderId == rider));
    }

    // S7: Rider with only terminal Trip may create again (predicate release).
    [Theory]
    [InlineData("COMPLETED")]
    [InlineData("CANCELLED")]
    [InlineData("MATCH_FAILED")]
    public async Task S7_TerminalTrip_ReleasesActiveSlot(string terminalState)
    {
        var rider = Rider();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var first = await handler.HandleAsync(rider, Key(), 10.772, 106.698, 10.818, 106.652, Now);
        Assert.Equal(CreateRideStatus.Created, first.Status);
        Assert.NotNull(first.Trip);

        // Controlled test setup (not a W5 workflow): move the row to a
        // terminal state directly. This tests the partial-index predicate.
        await db.Database.ExecuteSqlRawAsync(
            "UPDATE trips SET state = {0} WHERE trip_id = {1}", terminalState, first.Trip.TripId);
        db.ChangeTracker.Clear();

        var second = await handler.HandleAsync(rider, Key(), 10.780, 106.700, 10.820, 106.660, Now.AddMinutes(5));

        Assert.Equal(CreateRideStatus.Created, second.Status);
        Assert.NotNull(second.Trip);
        Assert.NotEqual(first.Trip.TripId, second.Trip.TripId);
    }

    // S8: commit succeeds but response is lost -> same-key retry recovers T.
    [Fact]
    public async Task S8_LostResponse_SameKeyRetry_RecoversCanonicalTrip()
    {
        var rider = Rider();
        var key = Key();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var committed = await handler.HandleAsync(rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        Assert.Equal(CreateRideStatus.Created, committed.Status);

        // Simulate the client discarding the response (timeout/unknown):
        // no new identity is generated; the same logical key is retried.
        db.ChangeTracker.Clear();
        var recovered = await handler.HandleAsync(rider, key, 10.772, 106.698, 10.818, 106.652, Now);

        Assert.Equal(CreateRideStatus.Replay, recovered.Status);
        Assert.NotNull(committed.Trip);
        Assert.NotNull(recovered.Trip);
        Assert.Equal(committed.Trip.TripId, recovered.Trip.TripId);
        Assert.Equal(committed.Trip.Fare.AmountMinor, recovered.Trip.Fare.AmountMinor);

        db.ChangeTracker.Clear();
        Assert.Equal(1, await db.Trips.CountAsync(r => r.RiderId == rider));
        Assert.Equal(1, await db.RideCreateKeys.CountAsync(r => r.RiderId == rider && r.IdempotencyKey == key));
    }

    // S9: invalid pickup/dropoff rejected before any side effect.
    [Theory]
    [InlineData(91.0, 0.0, 10.0, 0.0)]
    [InlineData(0.0, 181.0, 10.0, 0.0)]
    [InlineData(double.NaN, 0.0, 10.0, 0.0)]
    [InlineData(10.0, 0.0, -91.0, 0.0)]
    public async Task S9_InvalidCoordinates_RejectedWithoutSideEffect(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon)
    {
        var rider = Rider();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var result = await handler.HandleAsync(rider, Key(), pickupLat, pickupLon, dropoffLat, dropoffLon, Now);

        Assert.Equal(CreateRideStatus.ValidationFailure, result.Status);
        db.ChangeTracker.Clear();
        Assert.Equal(0, await db.Trips.CountAsync(r => r.RiderId == rider));
        Assert.Equal(0, await db.RideCreateKeys.CountAsync(r => r.RiderId == rider));
    }

    // S13: failure after claim but before commit leaves no orphan claim.
    [Fact]
    public async Task S13_RollbackAfterClaim_LeavesNoOrphanRows()
    {
        var rider = Rider();
        var key = Key();
        var tripId = Guid.NewGuid();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();

        await using var tx = await db.Database.BeginTransactionAsync();
        var inserted = await db.Database.ExecuteSqlRawAsync(
            """
            INSERT INTO ride_create_keys (rider_id, idempotency_key, request_fingerprint, trip_id, created_at)
            VALUES ({0}, {1}, {2}, {3}, {4})
            ON CONFLICT (rider_id, idempotency_key) DO NOTHING
            """,
            [rider, key, new string('a', 64), tripId, Now]);
        Assert.Equal(1, inserted);

        // Simulated crash before Trip insert/commit: roll back.
        await tx.RollbackAsync();
        db.ChangeTracker.Clear();

        Assert.Equal(0, await db.RideCreateKeys.CountAsync(r => r.RiderId == rider && r.IdempotencyKey == key));
        Assert.Equal(0, await db.Trips.CountAsync(r => r.TripId == tripId));
    }

    // Missing/invalid key and rider are validation failures, no side effect.
    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("   ")]
    public async Task InvalidKey_RejectedWithoutSideEffect(string? key)
    {
        var rider = Rider();
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        var handler = CreateHandler(db);

        var result = await handler.HandleAsync(rider, key!, 10.772, 106.698, 10.818, 106.652, Now);

        Assert.Equal(CreateRideStatus.ValidationFailure, result.Status);
        db.ChangeTracker.Clear();
        Assert.Equal(0, await db.Trips.CountAsync(r => r.RiderId == rider));
    }
}
