using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Tests.Domain;
using Xunit;

namespace Trip.Tests.Integration;

// Deterministic stale-writer proof on real PostgreSQL with two independent
// DbContexts. No threads, no delays, no retries: Context A commits Version
// N -> N+1, then Context B (loaded at N) must fail instead of silently
// overwriting the winner.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripConcurrencyTests
{
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public TripConcurrencyTests(TripPostgresFixture fixture)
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
    public async Task StaleWriter_DoesNotOverwriteWinner()
    {
        var tripId = Guid.Parse("b1b1b1b1-1111-4111-8111-111111111111");

        await using (var seed = CreateDbContext())
        {
            await seed.Database.MigrateAsync();
            var seedRepository = new TripRepository(seed);
            if (await seedRepository.GetAsync(tripId) is null)
            {
                await seedRepository.AddAsync(Trip.Domain.Trip.Create(
                    tripId,
                    "rider-w4-occ",
                    new GeoPoint(10.772, 106.698),
                    new GeoPoint(10.818, 106.652),
                    new FareSnapshot(185000, "VND", "v1", CreatedAt),
                    CreatedAt));
            }
        }

        // Both writers load the same base revision (Version 1).
        await using var contextA = CreateDbContext();
        await using var contextB = CreateDbContext();
        var repositoryA = new TripRepository(contextA);
        var repositoryB = new TripRepository(contextB);

        var tripA = await repositoryA.GetAsync(tripId);
        var tripB = await repositoryB.GetAsync(tripId);
        Assert.NotNull(tripA);
        Assert.NotNull(tripB);
        Assert.Equal(1, tripA.Version);
        Assert.Equal(1, tripB.Version);

        // Winner commits 1 -> 2.
        TripTestTransitions.TransitionTo(
            tripA,
            TripState.DriverReserved, new DateTime(2026, 9, 30, 8, 10, 0, DateTimeKind.Utc));
        await repositoryA.SaveAsync(tripA);

        // Stale loser attempts 1 -> 2 on the same base and must fail.
        TripTestTransitions.TransitionTo(
            tripB,
            TripState.Recovering, new DateTime(2026, 9, 30, 8, 11, 0, DateTimeKind.Utc));
        await Assert.ThrowsAsync<TripConcurrencyConflictException>(
            () => repositoryB.SaveAsync(tripB));

        // Final database state: the winner is intact, exactly at Version 2.
        await using var verify = CreateDbContext();
        var final = await new TripRepository(verify).GetAsync(tripId);
        Assert.NotNull(final);
        Assert.Equal(TripState.DriverReserved, final.State);
        Assert.Equal(2, final.Version);
        Assert.Equal(185000, final.Fare.AmountMinor);
    }

    [Fact]
    public async Task ConcurrencyToken_EnforcedByDatabase_WithoutRepository()
    {
        var tripId = Guid.Parse("b2b2b2b2-2222-4222-8222-222222222222");

        await using (var seed = CreateDbContext())
        {
            await seed.Database.MigrateAsync();
            var seedRepository = new TripRepository(seed);
            if (await seedRepository.GetAsync(tripId) is null)
            {
                await seedRepository.AddAsync(Trip.Domain.Trip.Create(
                    tripId,
                    "rider-w4-occ-raw",
                    new GeoPoint(10.772, 106.698),
                    new GeoPoint(10.818, 106.652),
                    new FareSnapshot(185000, "VND", "v1", CreatedAt),
                    CreatedAt));
            }
        }

        // Hold a tracked v1 row, then move the database to v2 underneath it.
        await using var holder = CreateDbContext();
        var held = await holder.Trips.SingleAsync(r => r.TripId == tripId);
        Assert.Equal(1, held.Version);

        await using (var winner = CreateDbContext())
        {
            var winning = await new TripRepository(winner).GetAsync(tripId);
            Assert.NotNull(winning);
            TripTestTransitions.TransitionTo(
                winning,
                TripState.DriverReserved, new DateTime(2026, 9, 30, 8, 10, 0, DateTimeKind.Utc));
            await new TripRepository(winner).SaveAsync(winning);
        }

        // The held v1 entry must fail at the database WHERE version = 1,
        // proving Version is a real EF concurrency token, not decoration.
        holder.Entry(held).Property(r => r.State).CurrentValue = "RECOVERING";
        await Assert.ThrowsAsync<DbUpdateConcurrencyException>(() => holder.SaveChangesAsync());
    }
}
