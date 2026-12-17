using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideConcurrencyTests
{
    private static readonly DateTime Now = new(2026, 9, 30, 11, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public CreateRideConcurrencyTests(TripPostgresFixture fixture)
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

    [Fact]
    public async Task SameKeyConcurrent_ReplaysSingleTrip()
    {
        var rider = "rider-s2-a-" + Guid.NewGuid().ToString("N");
        var key = "key-s2-a-" + Guid.NewGuid().ToString("N");
        await using (var init = CreateDbContext())
        {
            await init.Database.MigrateAsync();
        }

        var barrier = new Barrier(2);
        async Task<CreateRideResult> AttemptAsync()
        {
            await using var db = CreateDbContext();
            var handler = CreateHandler(db);
            barrier.SignalAndWait(TimeSpan.FromSeconds(30));
            return await handler.HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        }

        var winner = Task.Run(AttemptAsync);
        var loser = Task.Run(AttemptAsync);
        var results = await Task.WhenAll(winner, loser);

        var created = results.Count(r => r.Status == CreateRideStatus.Created);
        var replayed = results.Count(r => r.Status == CreateRideStatus.Replay);

        await using var diag = CreateDbContext();
        var diagTrips = await diag.Trips.CountAsync(r => r.RiderId == rider);
        var diagClaims = await diag.RideCreateKeys.CountAsync(
            r => r.RiderId == rider && r.IdempotencyKey == key);
        var diagKinds = string.Join(
            ",", results.Select(r => r.Status.ToString()).OrderBy(s => s));
        Assert.True(
            created == 1 && replayed == 1,
            $"SameKeyConcurrent expected 1 Created + 1 Replay but observed kinds=[{diagKinds}] trips={diagTrips} claims={diagClaims}.");

        var tripIds = results.Select(r => r.Trip!.TripId).Distinct().ToList();
        Assert.Single(tripIds);

        var fares = results.Select(r => r.Trip!.Fare.AmountMinor).Distinct().ToList();
        Assert.Single(fares);

        await using var verify = CreateDbContext();
        Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));
        Assert.Equal(1, await verify.RideCreateKeys.CountAsync(
            r => r.RiderId == rider && r.IdempotencyKey == key));
        var claim = await verify.RideCreateKeys.SingleAsync(
            r => r.RiderId == rider && r.IdempotencyKey == key);
        Assert.Equal(tripIds[0], claim.TripId);
    }

    [Fact]
    public async Task SameKeyConflictingConcurrent_OneWinnerOneConflict()
    {
        var rider = "rider-s2-b-" + Guid.NewGuid().ToString("N");
        var key = "key-s2-b-" + Guid.NewGuid().ToString("N");
        await using (var init = CreateDbContext())
        {
            await init.Database.MigrateAsync();
        }

        var barrier = new Barrier(2);
        var taskX = Task.Run(async () =>
        {
            await using var db = CreateDbContext();
            barrier.SignalAndWait(TimeSpan.FromSeconds(30));
            return await CreateHandler(db).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        });
        var taskY = Task.Run(async () =>
        {
            await using var db = CreateDbContext();
            barrier.SignalAndWait(TimeSpan.FromSeconds(30));
            return await CreateHandler(db).HandleAsync(
                rider, key, 10.775, 106.700, 10.820, 106.660, Now);
        });

        var results = await Task.WhenAll(taskX, taskY);

        var created = results.Count(r => r.Status is CreateRideStatus.Created);
        var conflicts = results.Count(r => r.Status is CreateRideStatus.IdempotencyConflict);
        Assert.Equal(1, created);
        Assert.Equal(1, conflicts);

        await using var verify = CreateDbContext();
        Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));
        var claim = await verify.RideCreateKeys.SingleAsync(
            r => r.RiderId == rider && r.IdempotencyKey == key);
        var winner = results.Single(r => r.Status is CreateRideStatus.Created);
        Assert.Equal(winner.Trip!.TripId, claim.TripId);
        // Loser points at the same canonical Trip as conflict resource.
        var loser = results.Single(r => r.Status is CreateRideStatus.IdempotencyConflict);
        Assert.Equal(claim.TripId, loser.ConflictingTripId);
    }

    [Fact]
    public async Task DifferentKeysSameRiderConcurrent_OneActiveTripWins()
    {
        var rider = "rider-s2-c-" + Guid.NewGuid().ToString("N");
        var key1 = "key-s2-c1-" + Guid.NewGuid().ToString("N");
        var key2 = "key-s2-c2-" + Guid.NewGuid().ToString("N");
        await using (var init = CreateDbContext())
        {
            await init.Database.MigrateAsync();
        }

        var barrier = new Barrier(2);
        Task<CreateRideResult> AttemptAsync(string attemptKey) => RunAttempt(attemptKey);
        Task<CreateRideResult> RunAttempt(string attemptKey) => Task.Run(async () =>
        {
            await using var db = CreateDbContext();
            barrier.SignalAndWait(TimeSpan.FromSeconds(30));
            return await CreateHandler(db).HandleAsync(
                rider, attemptKey, 10.772, 106.698, 10.818, 106.652, Now);
        });

        var results = await Task.WhenAll(AttemptAsync(key1), AttemptAsync(key2));

        var created = results.Count(r => r.Status is CreateRideStatus.Created);
        var conflicts = results.Count(r => r.Status is CreateRideStatus.ActiveTripConflict);
        Assert.Equal(1, created);
        Assert.Equal(1, conflicts);

        await using var verify = CreateDbContext();
        var activeCount = await verify.Trips.CountAsync(r =>
            r.RiderId == rider &&
            r.State != "COMPLETED" && r.State != "CANCELLED" && r.State != "MATCH_FAILED");
        Assert.Equal(1, activeCount);

        // Exactly one logical CreateRide committed its identity; the loser
        // rolled back claim + Trip together (no orphan loser row).
        Assert.Equal(1, await verify.RideCreateKeys.CountAsync(r => r.RiderId == rider));
        Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));

        var winner = results.Single(r => r.Status is CreateRideStatus.Created);
        var loser = results.Single(r => r.Status is CreateRideStatus.ActiveTripConflict);
        Assert.Equal(winner.Trip!.TripId, loser.ConflictingTripId);
    }
}
