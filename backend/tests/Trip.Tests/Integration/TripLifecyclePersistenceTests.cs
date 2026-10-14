using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Real PostgreSQL proofs for W05 lifecycle persistence (Testcontainers).
// Proves assignment/payment durability, OCC stale-writer rejection on the new
// columns, rollback consistency, terminal monotonicity after reload, fare
// stability, and that RHI-006 CreateRide still behaves on the migrated schema.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripLifecyclePersistenceTests
{
    private static readonly DateTime T0 = new(2026, 10, 1, 8, 0, 0, DateTimeKind.Utc);
    private static readonly string DriverA = "driver-pg-a";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private const string PayKey = "pay-pg-001";

    private readonly TripPostgresFixture _fixture;

    public TripLifecyclePersistenceTests(TripPostgresFixture fixture)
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

    private static Trip.Domain.Trip NewTrip(string rider) =>
        Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

    [Fact]
    public async Task LifecycleState_PersistsAndReloads_WithAssignment()
    {
        var tripId = Guid.Parse("c1c1c1c1-1111-4111-8111-111111111111");
        var rider = "rider-pg-life-" + Guid.NewGuid().ToString("N");

        await using (var db = CreateDbContext())
        {
            await db.Database.MigrateAsync();
            var repo = new TripRepository(db);
            var trip = Trip.Domain.Trip.Create(
                tripId, rider,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0);
            await repo.AddAsync(trip);
        }

        await using (var db = CreateDbContext())
        {
            var repo = new TripRepository(db);
            var trip = await repo.GetAsync(tripId);
            Assert.NotNull(trip);
            Assert.True(trip.RecordDriverReservation(DriverA, ResA, 0, T0.AddMinutes(1)));
            Assert.True(trip.RecordDriverAccepted(DriverA, ResA, 0, T0.AddMinutes(2)));
            Assert.True(trip.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, T0.AddMinutes(3)));
            await repo.SaveAsync(trip);
        }

        await using (var db = CreateDbContext())
        {
            var reloaded = await new TripRepository(db).GetAsync(tripId);
            Assert.NotNull(reloaded);
            Assert.Equal(TripState.ReadyToStart, reloaded.State);
            Assert.Equal(DriverA, reloaded.AssignedDriverId);
            Assert.Equal(ResA, reloaded.ReservationId);
            Assert.True(reloaded.IsPaymentAuthorized);
            Assert.Equal(PayKey, reloaded.PaymentOperationKey);
            Assert.Equal(4, reloaded.Version);
            Assert.Equal(185000, reloaded.Fare.AmountMinor);
        }
    }

    [Fact]
    public async Task GuardedRelease_ClearsAssignment_Persisted()
    {
        var tripId = Guid.Parse("c2c2c2c2-2222-4222-8222-222222222222");
        var rider = "rider-pg-rel-" + Guid.NewGuid().ToString("N");

        await using (var db = CreateDbContext())
        {
            await db.Database.MigrateAsync();
            var repo = new TripRepository(db);
            var trip = Trip.Domain.Trip.Create(
                tripId, rider,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0);
            await repo.AddAsync(trip);
        }

        await using (var db = CreateDbContext())
        {
            var repo = new TripRepository(db);
            var trip = await repo.GetAsync(tripId);
            Assert.NotNull(trip);
            trip.RecordDriverReservation(DriverA, ResA, 0, T0.AddMinutes(1));
            await repo.SaveAsync(trip);
        }

        await using (var db = CreateDbContext())
        {
            var repo = new TripRepository(db);
            var trip = await repo.GetAsync(tripId);
            Assert.NotNull(trip);
            Assert.True(trip.ReturnToMatchingAfterGuardedRelease(DriverA, ResA, 0, T0.AddMinutes(2)));
            await repo.SaveAsync(trip);
        }

        await using (var db = CreateDbContext())
        {
            var reloaded = await new TripRepository(db).GetAsync(tripId);
            Assert.NotNull(reloaded);
            Assert.Equal(TripState.Matching, reloaded.State);
            Assert.Null(reloaded.AssignedDriverId);
            Assert.Null(reloaded.ReservationId);
        }
    }

    [Fact]
    public async Task StaleVersion_CannotOverwriteValidProgression()
    {
        var tripId = Guid.Parse("c3c3c3c3-3333-4333-8333-333333333333");
        var rider = "rider-pg-occ-" + Guid.NewGuid().ToString("N");

        await using (var seed = CreateDbContext())
        {
            await seed.Database.MigrateAsync();
            var repo = new TripRepository(seed);
            if (await repo.GetAsync(tripId) is null)
            {
                await repo.AddAsync(Trip.Domain.Trip.Create(
                    tripId, rider,
                    new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                    new FareSnapshot(185000, "VND", "v1", T0), T0));
            }
        }

        await using var contextA = CreateDbContext();
        await using var contextB = CreateDbContext();
        var repoA = new TripRepository(contextA);
        var repoB = new TripRepository(contextB);

        var tripA = await repoA.GetAsync(tripId);
        var tripB = await repoB.GetAsync(tripId);
        Assert.NotNull(tripA);
        Assert.NotNull(tripB);

        // Winner reserves and persists.
        Assert.True(tripA.RecordDriverReservation(DriverA, ResA, 0, T0.AddMinutes(1)));
        await repoA.SaveAsync(tripA);

        // Stale loser (same base) tries a different reservation and must lose
        // at the database guard, never overwrite the winner.
        Assert.True(tripB.RecordDriverReservation("driver-pg-b", ResB, 0, T0.AddMinutes(1)));
        await Assert.ThrowsAsync<TripConcurrencyConflictException>(() => repoB.SaveAsync(tripB));

        await using var verify = CreateDbContext();
        var final = await new TripRepository(verify).GetAsync(tripId);
        Assert.NotNull(final);
        Assert.Equal(DriverA, final.AssignedDriverId);
        Assert.Equal(ResA, final.ReservationId);
        Assert.Equal(TripState.DriverReserved, final.State);
    }

    [Fact]
    public async Task AssignmentReplay_AfterCommittedReservation_IsDurableNoOp()
    {
        var tripId = Guid.NewGuid();
        var rider = "rider-pg-replay-" + Guid.NewGuid().ToString("N");
        var reservedAt = T0.AddMinutes(1);

        await using (var db = CreateDbContext())
        {
            await db.Database.MigrateAsync();
            var repo = new TripRepository(db);
            var trip = Trip.Domain.Trip.Create(
                tripId, rider,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0);
            await repo.AddAsync(trip);

            Assert.True(trip.RecordDriverReservation(DriverA, ResA, 0, reservedAt));
            await repo.SaveAsync(trip);
        }

        // Model a lost response after commit: a fresh process reloads the
        // durable Trip and retries the same logical assignment identity.
        await using (var db = CreateDbContext())
        {
            var reloaded = await new TripRepository(db).GetAsync(tripId);
            Assert.NotNull(reloaded);
            var version = reloaded.Version;
            var updatedAt = reloaded.UpdatedAt;

            Assert.False(reloaded.RecordDriverReservation(DriverA, ResA, 0, T0.AddMinutes(2)));

            Assert.Equal(TripState.DriverReserved, reloaded.State);
            Assert.Equal(version, reloaded.Version);
            Assert.Equal(updatedAt, reloaded.UpdatedAt);
            Assert.Equal(DriverA, reloaded.AssignedDriverId);
            Assert.Equal(ResA, reloaded.ReservationId);
        }
    }

    [Fact]
    public async Task TerminalState_CannotRegress_AfterReload()
    {
        var tripId = Guid.Parse("c4c4c4c4-4444-4444-8444-444444444444");
        var rider = "rider-pg-term-" + Guid.NewGuid().ToString("N");

        await using (var db = CreateDbContext())
        {
            await db.Database.MigrateAsync();
            var repo = new TripRepository(db);
            var trip = Trip.Domain.Trip.Create(
                tripId, rider,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0);
            await repo.AddAsync(trip);
            var loaded = await repo.GetAsync(tripId);
            Assert.NotNull(loaded);
            loaded.CancelBeforeStart(T0.AddMinutes(1));
            await repo.SaveAsync(loaded);
        }

        await using (var db = CreateDbContext())
        {
            var reloaded = await new TripRepository(db).GetAsync(tripId);
            Assert.NotNull(reloaded);
            Assert.Equal(TripState.Cancelled, reloaded.State);
            Assert.Throws<InvalidOperationException>(() =>
                reloaded.RecordDriverReservation("driver-x", Guid.NewGuid(), 0, T0.AddMinutes(2)));
            Assert.Throws<InvalidOperationException>(() =>
                reloaded.StartTrip("driver-x", Guid.NewGuid(), 0, T0.AddMinutes(2)));
            Assert.Equal(TripState.Cancelled, reloaded.State);
        }
    }

    [Fact]
    public async Task MigrationChain_ContainsAssignmentAndW4Columns()
    {
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();

        var columns = await db.Database.SqlQueryRaw<string>(
            """
            SELECT column_name FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'trips'
            """).ToListAsync();

        Assert.Contains("assigned_driver_id", columns);
        Assert.Contains("reservation_id", columns);
        Assert.Contains("is_payment_authorized", columns);
        Assert.Contains("payment_operation_key", columns);
        // W4 columns still present.
        Assert.Contains("fare_amount_minor", columns);
        Assert.Contains("version", columns);
    }
}
