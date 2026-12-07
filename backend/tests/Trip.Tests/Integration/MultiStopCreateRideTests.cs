using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Multi-stop CreateRide proofs on real PostgreSQL: a quote issued for one
// ordered stop list is redeemable only by that exact list, and the created
// Trip persists/returns the stops. Shares the Trip test container collection.
[Collection(TripDatabaseCollection.Name)]
public sealed class MultiStopCreateRideTests
{
    private static readonly DateTime Now = new(2026, 11, 27, 8, 1, 0, DateTimeKind.Utc);
    private static readonly GeoPoint Stop = new(10.800, 106.680);
    private static readonly GeoPoint OtherStop = new(10.790, 106.670);

    private readonly TripPostgresFixture _fixture;

    public MultiStopCreateRideTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    private DbContextOptions<TripDbContext> DbOptions() =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_fixture.ConnectionString).Options;

    private TripDbContext CreateDbContext() => new(DbOptions());

    private CreateRideHandler CreateHandler(TripDbContext db) =>
        new(new TripRepository(db), new CommittedRideReader(DbOptions()));

    private static string Rider() => "rider-multi-stop-" + Guid.NewGuid().ToString("N");

    private static string Key() => "key-multi-stop-" + Guid.NewGuid().ToString("N");

    private static RideQuote NewQuote(IReadOnlyList<GeoPoint> stops)
    {
        Assert.True(RideQuotePolicy.TryCreate(
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            PricingTestData.At, TripServiceTier.Motorbike, TripPaymentMethod.Cash,
            out var quote, out var error, stops));
        Assert.Null(error);
        return quote;
    }

    private static TripQuote PersistQuote(TripDbContext db, string rider, RideQuote quote)
    {
        var row = TripQuote.Create(
            quote, rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, quote.Fare.FrozenAt);
        db.Quotes.Add(row);
        db.SaveChanges();
        return row;
    }

    private async Task<CreateRideResult> CreateAsync(
        string rider, string key, Guid quoteId, IReadOnlyList<GeoPoint> stops, TripDbContext db) =>
        await CreateHandler(db).HandleAsync(
            rider, key,
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            Now, TripServiceTier.Motorbike, TripPaymentMethod.Cash, quoteId,
            default, null, stops);

    [Fact]
    public async Task MatchingQuoteAndStops_CreatesTrip_AndReturnsStops()
    {
        var rider = Rider();
        var quote = NewQuote([Stop]);
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        PersistQuote(db, rider, quote);
        db.ChangeTracker.Clear();

        var result = await CreateAsync(rider, Key(), quote.QuoteId, [Stop], db);

        Assert.Equal(CreateRideStatus.Created, result.Status);
        Assert.NotNull(result.Trip);
        Assert.Single(result.Trip.Stops);
        Assert.Equal(Stop, result.Trip.Stops[0]);

        db.ChangeTracker.Clear();
        var row = await db.Trips.SingleAsync(t => t.TripId == result.Trip.TripId);
        Assert.NotNull(row.Stops);
        Assert.Contains("latitude", row.Stops);

        var reloaded = await new TripRepository(db).GetAsync(result.Trip.TripId);
        Assert.NotNull(reloaded);
        Assert.Single(reloaded.Stops);
        Assert.Equal(Stop, reloaded.Stops[0]);
    }

    [Fact]
    public async Task DifferentStops_AreRejectedAsQuoteInvalid()
    {
        var rider = Rider();
        var quote = NewQuote([Stop]);
        await using var db = CreateDbContext();
        await db.Database.MigrateAsync();
        PersistQuote(db, rider, quote);
        db.ChangeTracker.Clear();

        var result = await CreateAsync(rider, Key(), quote.QuoteId, [OtherStop], db);

        Assert.Equal(CreateRideStatus.QuoteRejected, result.Status);
        Assert.Equal(QuoteLockPolicy.QuoteInvalid, result.ErrorCode);
        db.ChangeTracker.Clear();
        Assert.Equal(0, await db.Trips.CountAsync(t => t.RiderId == rider));
    }

    [Fact]
    public async Task ThreeStops_AreRejectedBeforePersistence()
    {
        await using var db = CreateDbContext();
        var result = await CreateAsync(
            Rider(), Key(), Guid.NewGuid(),
            [Stop, OtherStop, new GeoPoint(10.805, 106.660)], db);

        Assert.Equal(CreateRideStatus.ValidationFailure, result.Status);
    }
}
