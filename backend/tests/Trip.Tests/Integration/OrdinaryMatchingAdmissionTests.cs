using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Infrastructure.Persistence;
using TripAggregate = global::Trip.Domain.Trip;
using Xunit;

namespace Trip.Tests.Integration;

// The ordinary matching admission is committed with CreateRide and the
// candidate-start authority re-reads the live Trip window before Matching may
// claim an attempt.
[Collection(TripDatabaseCollection.Name)]
public sealed class OrdinaryMatchingAdmissionTests(TripPostgresFixture fixture)
{
    private static readonly DateTime Now = new(2026, 10, 29, 9, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    private CreateRideHandler Handler(TripDbContext db) =>
        new(new TripRepository(db), new CommittedRideReader(Options),
            new TripMatchingAdmissionOptions { Enabled = true });

    private static string Rider() => "rider-ordinary-" + Guid.NewGuid().ToString("N");
    private static string Key() => "key-" + Guid.NewGuid().ToString("N");

    private async Task<(TripAggregate Trip, CreateRideHandler Handler, TripDbContext Db)> CreateAsync(string rider, string key)
    {
        var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var handler = Handler(db);
        var result = await handler.HandleAsync(rider, key, 10.762, 106.682, 10.800, 106.700, Now);
        Assert.Equal(CreateRideStatus.Created, result.Status);
        return (result.Trip!, handler, db);
    }

    [Fact]
    public async Task CreateRideStagesExactlyOneDeterministicRideRequestedCommand()
    {
        var rider = Rider();
        var key = Key();
        var (trip, handler, db) = await CreateAsync(rider, key);
        await using var _ = db;

        db.ChangeTracker.Clear();
        var rows = await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "RideRequested").ToListAsync();
        var row = Assert.Single(rows);
        Assert.Equal("Trip", row.AggregateType);
        Assert.Equal(1, row.AggregateVersion);
        Assert.Equal("RideRequested", row.MessageType);
        Assert.Equal("ride.commands.v1", row.Exchange);
        Assert.Equal("ride.requested", row.RoutingKey);
        Assert.Equal(trip.TripId.ToString("D"), row.CorrelationId);
        Assert.False(string.IsNullOrWhiteSpace(row.CausationId));
        Assert.Equal(TripOutboxMessage.Identity(trip.TripId, "matching-request-r0"), row.MessageId);
        Assert.Equal("PENDING", row.Status);
        using var payload = JsonDocument.Parse(row.Payload);
        Assert.Equal(trip.TripId, payload.RootElement.GetProperty("tripId").GetGuid());
        Assert.Equal(0, payload.RootElement.GetProperty("matchingRound").GetInt32());
        Assert.Equal(10.762, payload.RootElement.GetProperty("pickupLatitude").GetDouble(), 6);
        Assert.Equal(106.682, payload.RootElement.GetProperty("pickupLongitude").GetDouble(), 6);

        var replay = await handler.HandleAsync(rider, key, 10.762, 106.682, 10.800, 106.700, Now.AddMinutes(1));
        Assert.Equal(CreateRideStatus.Replay, replay.Status);
        db.ChangeTracker.Clear();
        Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "RideRequested").ToListAsync());
    }

    [Fact]
    public async Task DisabledAdmissionStagesNoMatchingCommand()
    {
        var rider = Rider();
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var handler = new CreateRideHandler(new TripRepository(db), new CommittedRideReader(Options));
        var result = await handler.HandleAsync(rider, Key(), 10.762, 106.682, 10.800, 106.700, Now);

        Assert.Equal(CreateRideStatus.Created, result.Status);
        db.ChangeTracker.Clear();
        Assert.Empty(await db.Outbox.Where(x => x.AggregateId == result.Trip!.TripId &&
            x.MessageType == "RideRequested").ToListAsync());
    }

    [Fact]
    public async Task CandidateStartIsPermittedOnlyForTheLiveMatchingRound()
    {
        var (trip, _, db) = await CreateAsync(Rider(), Key());
        await using var _ = db;
        var authority = new TripCandidateStartAuthorityService(Options);

        Assert.True((await authority.CheckAsync(new(trip.TripId, 0), default)).Permitted);
        Assert.False((await authority.CheckAsync(new(trip.TripId, 1), default)).Permitted);

        // DRIVER_RESERVED is no longer a candidate-start window.
        var recorded = await new RecordDriverReservationHandler(Options).HandleAsync(
            new(trip.TripId, "driver-ordinary", Guid.NewGuid(), 0, 1), Now);
        Assert.Equal(RecordDriverReservationStatus.Applied, recorded.Status);
        var assigned = await authority.CheckAsync(new(trip.TripId, 0), default);
        Assert.False(assigned.Permitted);
        Assert.Equal("trip-not-matching", assigned.Reason);
    }

    [Fact]
    public async Task CandidateStartIsDeniedAfterCancellation()
    {
        var rider = Rider();
        var (trip, _, db) = await CreateAsync(rider, Key());
        await using var _ = db;
        var cancelled = await new CancelTripHandler(Options).HandleAsync(trip.TripId, rider, 1, default);
        Assert.Equal(CancelTripStatus.Cancelled, cancelled.Status);

        var decision = await new TripCandidateStartAuthorityService(Options)
            .CheckAsync(new(trip.TripId, 0), default);
        Assert.False(decision.Permitted);
        Assert.Equal("trip-not-matching", decision.Reason);
    }

    [Fact]
    public async Task ReplacementRoundRequiresAnActiveAdmission()
    {
        var (trip, _, db) = await CreateAsync(Rider(), Key());
        await using var _ = db;
        db.ChangeTracker.Clear();
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE trips SET state = 'MATCHING', matching_round = 1, rescue_count = 1,
                assigned_driver_id = NULL, reservation_id = NULL, version = version + 1
            WHERE trip_id = {trip.TripId}
            """);
        var authority = new TripCandidateStartAuthorityService(Options);

        var missing = await authority.CheckAsync(new(trip.TripId, 1), default);
        Assert.False(missing.Permitted);
        Assert.Equal("replacement-not-admitted", missing.Reason);

        db.ReplacementAdmissions.Add(new TripReplacementAdmission
        {
            TripId = trip.TripId, SupersededMatchingRound = 0, NewMatchingRound = 1,
            DriverId = "driver-old", ReservationId = Guid.NewGuid(), SourceOperationId = Guid.NewGuid(),
            TripVersion = 2, AdmittedAt = Now,
        });
        await db.SaveChangesAsync();
        Assert.True((await authority.CheckAsync(new(trip.TripId, 1), default)).Permitted);

        var admission = await db.ReplacementAdmissions.SingleAsync(x => x.TripId == trip.TripId);
        admission.RevokedAt = Now;
        admission.RevokedReason = "trip-cancelled";
        await db.SaveChangesAsync();
        var revoked = await authority.CheckAsync(new(trip.TripId, 1), default);
        Assert.False(revoked.Permitted);
        Assert.Equal("replacement-revoked", revoked.Reason);
    }
}
