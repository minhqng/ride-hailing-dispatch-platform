using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripCancellationTests(TripPostgresFixture fixture)
{
    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    private async Task<Trip.Domain.Trip> Seed(int phase)
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
            new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
        if (phase >= 1) trip.RecordDriverReservation("driver-cancel", Guid.NewGuid(), 0, now);
        if (phase >= 2) trip.RecordDriverAccepted(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, now);
        if (phase >= 3) trip.MarkPaymentAuthorized(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, "authorize-" + trip.TripId, now);
        if (phase >= 4) trip.StartTrip(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, now);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    [Fact]
    public async Task Failure_after_save_before_commit_rolls_back_Trip_and_cleanup_together()
    {
        var trip = await Seed(3);
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(fixture.ConnectionString)
            .AddInterceptors(new FailAfterSave()).Options;
        var result = await new CancelTripHandler(options).HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        Assert.Equal(CancelTripStatus.Unknown, result.Status);
        await using var db = new TripDbContext(Options);
        var saved = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(TripState.ReadyToStart, saved.State);
        Assert.False(await db.CleanupIntents.AnyAsync(x => x.TripId == trip.TripId));
        Assert.Equal(CancelTripStatus.Cancelled,
            (await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, trip.Version)).Status);
    }
    private sealed class FailAfterSave : SaveChangesInterceptor
    {
        public override ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData eventData,
            int result, CancellationToken cancellationToken = default) => throw new IOException("Injected before transaction commit");
    }

    [Theory]
    [InlineData(0, 0)] [InlineData(1, 1)] [InlineData(2, 1)] [InlineData(3, 2)]
    public async Task Cancellation_commits_exact_cleanup_and_replays(int phase, int obligations)
    {
        var trip = await Seed(phase);
        var handler = new CancelTripHandler(Options);
        var result = await handler.HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        Assert.Equal(CancelTripStatus.Cancelled, result.Status);
        Assert.Equal(TripState.Cancelled, result.Snapshot!.State);
        var replay = await handler.HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        Assert.Equal(result.Snapshot.Version, replay.Snapshot!.Version);
        await using var db = new TripDbContext(Options);
        var intents = await db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync();
        Assert.Equal(obligations, intents.Count);
        if (phase > 0) Assert.Contains(intents, x => x.Kind == "ReleaseReservation" &&
            x.Identity == trip.ReservationId!.Value.ToString("D") && x.DriverId == trip.AssignedDriverId);
        if (phase == 3) Assert.Contains(intents, x => x.Kind == "VoidAuthorization" && x.Identity == trip.PaymentOperationKey);
    }

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)]
    public async Task Cancellation_stages_matching_evidence_for_every_pre_start_state(int phase)
    {
        var trip = await Seed(phase);
        var handler = new CancelTripHandler(Options);
        Assert.Equal(CancelTripStatus.Cancelled,
            (await handler.HandleAsync(trip.TripId, trip.RiderId, trip.Version)).Status);

        await using var db = new TripDbContext(Options);
        var rows = await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "MatchingCancellationRequested").ToListAsync();
        var row = Assert.Single(rows);
        Assert.Equal("ride.matching-cancelled", row.RoutingKey);
        Assert.Equal(trip.MatchingRound, 0);
        Assert.True(row.AggregateVersion > trip.Version);
        using var payload = JsonDocument.Parse(row.Payload);
        Assert.Equal(trip.TripId, payload.RootElement.GetProperty("tripId").GetGuid());
        Assert.Equal(0, payload.RootElement.GetProperty("matchingRound").GetInt32());
        Assert.Equal("rider-cancelled", payload.RootElement.GetProperty("reason").GetString());

        var replay = await handler.HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        Assert.Equal(CancelTripStatus.Cancelled, replay.Status);
        Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "MatchingCancellationRequested").ToListAsync());
    }

    [Fact]
    public async Task In_progress_foreign_rider_and_stale_version_cannot_cancel()
    {
        var trip = await Seed(4);
        var handler = new CancelTripHandler(Options);
        Assert.Equal(CancelTripStatus.NotFound, (await handler.HandleAsync(trip.TripId, "other", trip.Version)).Status);
        Assert.Equal(CancelTripStatus.Conflict, (await handler.HandleAsync(trip.TripId, trip.RiderId, trip.Version)).Status);
        var matching = await Seed(0);
        Assert.Equal(CancelTripStatus.Conflict, (await handler.HandleAsync(matching.TripId, matching.RiderId, 999)).Status);
    }

    [Fact]
    public async Task Late_reservation_is_durable_cleanup_without_terminal_reactivation()
    {
        var trip = await Seed(0);
        await new CancelTripHandler(Options).HandleAsync(trip.TripId, trip.RiderId, trip.Version);
        var command = new RecordDriverReservationCommand(trip.TripId, "late-driver", Guid.NewGuid(), 0, trip.Version);
        var handler = new RecordDriverReservationHandler(Options);
        for (var i = 0; i < 2; i++)
            Assert.Equal(RecordDriverReservationStatus.CleanupRequired,
                (await handler.HandleAsync(command, DateTime.UtcNow)).Status);
        await using var db = new TripDbContext(Options);
        var saved = await new TripRepository(db).GetAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, saved!.State);
        Assert.Null(saved.ReservationId);
        Assert.Single(await db.CleanupIntents.Where(x => x.TripId == trip.TripId).ToListAsync());
    }

    [Fact]
    public async Task Cancel_reserve_race_retains_exact_obligation_after_same_version_refetch()
    {
        var trip = await Seed(0);
        var reservation = Guid.NewGuid();
        var cancel = new CancelTripHandler(Options);
        var reserve = new RecordDriverReservationHandler(Options);
        await Task.WhenAll(cancel.HandleAsync(trip.TripId, trip.RiderId, trip.Version),
            reserve.HandleAsync(new(trip.TripId, "race-driver", reservation, 0, trip.Version), DateTime.UtcNow));
        await using var db = new TripDbContext(Options);
        var current = (await new TripRepository(db).GetAsync(trip.TripId))!;
        Assert.Equal(CancelTripStatus.Cancelled, (await cancel.HandleAsync(trip.TripId, trip.RiderId, current.Version)).Status);
        Assert.Single(await db.CleanupIntents.Where(x => x.TripId == trip.TripId &&
            x.Identity == reservation.ToString("D")).ToListAsync());
    }
}
