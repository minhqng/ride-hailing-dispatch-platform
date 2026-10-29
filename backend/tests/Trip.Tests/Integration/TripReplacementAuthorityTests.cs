using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

// #92: the production Trip side of replacement authority. The admission and
// outbox command are written atomically with the rescue conclusion; the
// authority only grants an exact, live, unrevoked window with Driver's exact
// historical released_at.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripReplacementAuthorityTests(TripPostgresFixture fixture)
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static readonly DateTime T0 = new(2026, 10, 25, 0, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    private sealed record RescueLineage(string DriverId, Guid Reservation, int OldRound);

    private async Task<(Guid TripId, string RiderId, RescueLineage Lineage, long NewVersion)> RescuedAsync()
    {
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-replacement-" + Guid.NewGuid().ToString("N"),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);
        await using (var db = new TripDbContext(Options))
        {
            await db.Database.MigrateAsync();
            await new TripRepository(db).AddAsync(trip);
        }

        var driverId = "driver-replacement-a-" + Guid.NewGuid().ToString("N")[..8];
        var reservation = Guid.NewGuid();
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(DriverMessage("DriverReserved", trip.TripId, driverId, reservation, 0, 1), default);
        await handler.HandleAsync(DriverMessage("DriverAccepted", trip.TripId, driverId, reservation, 0, 2), default);
        await handler.HandleAsync(Payment("PaymentAuthorized", trip.TripId,
            TripWorkflow.OperationKey(trip.TripId, "authorize", 0)), default);

        var current = await LoadAsync(trip.TripId);
        var rescue = await new RescueTripHandler(Options).HandleAsync(trip.TripId, driverId,
            current.Version, reservation, 0, T0.AddMinutes(1));
        Assert.Equal(RescueTripStatus.Applied, rescue.Status);

        await handler.HandleAsync(DriverMessage("DriverReservationReleased", trip.TripId, driverId, reservation, 0, 3), default);
        var recovered = await LoadAsync(trip.TripId);
        Assert.Equal(TripState.Matching, recovered.State);
        Assert.Equal(1, recovered.MatchingRound);
        return (trip.TripId, trip.RiderId, new RescueLineage(driverId, reservation, 0), recovered.Version);
    }

    private static MessageEnvelopeV1<JsonElement> DriverMessage(string type, Guid tripId,
        string driverId, Guid reservation, int round, long version) => new(Guid.NewGuid(), type, 1,
        DateTimeOffset.UtcNow, "replacement-flow", "replacement-cause", driverId, version,
        JsonSerializer.SerializeToElement(new TripIntegrationFact(tripId, round, driverId, reservation,
            OperationId: type == "DriverAccepted" ? Guid.NewGuid() : null), Web));

    private static MessageEnvelopeV1<JsonElement> Payment(string type, Guid tripId, string authorizationKey)
    {
        var messageId = Guid.NewGuid();
        var operationId = Guid.NewGuid();
        return new(messageId, type, 1, DateTimeOffset.UtcNow, "replacement-flow", "replacement-cause",
            operationId.ToString("D"), null, JsonSerializer.SerializeToElement(new
            {
                messageId, messageType = type, schemaVersion = 1, tripId,
                operationId, operationKey = authorizationKey,
                paymentStatus = "AUTHORIZED", amountMinor = 185000, currency = "VND",
                occurredAt = DateTimeOffset.UtcNow
            }, Web));
    }

    private async Task<Trip.Domain.Trip> LoadAsync(Guid tripId)
    {
        await using var db = new TripDbContext(Options);
        return TripMapper.ToDomain(await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId));
    }

    private sealed class Evidence(DriverReplacementEvidence reply) : IDriverReplacementEvidence
    {
        public Task<DriverReplacementEvidence> QueryAsync(TripReplacementAttempt identity, CancellationToken ct) =>
            Task.FromResult(reply);
    }

    [Fact]
    public async Task Rescue_conclusion_stages_one_exact_admission_and_outbox_command()
    {
        var (tripId, _, lineage, newVersion) = await RescuedAsync();

        await using var db = new TripDbContext(Options);
        var admission = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        Assert.Equal(lineage.OldRound, admission.SupersededMatchingRound);
        Assert.Equal(1, admission.NewMatchingRound);
        Assert.Equal(lineage.DriverId, admission.DriverId);
        Assert.Equal(lineage.Reservation, admission.ReservationId);
        Assert.Equal(TripReplacementIdentity.SourceOperationId(tripId, lineage.Reservation), admission.SourceOperationId);
        Assert.Equal(newVersion, admission.TripVersion);
        Assert.Null(admission.RevokedAt);

        var message = await db.Outbox.AsNoTracking().SingleAsync(x =>
            x.AggregateId == tripId && x.MessageType == "RideRequested");
        Assert.Equal(TripReplacementIdentity.OutboxIntent(lineage.Reservation), $"rescue-replacement/{lineage.Reservation:D}");
        Assert.Equal(TripOutboxMessage.Identity(tripId, TripReplacementIdentity.OutboxIntent(lineage.Reservation)), message.MessageId);
        Assert.Equal(newVersion, message.AggregateVersion);
        Assert.Equal(admission.SourceOperationId.ToString("D"), message.CausationId);
        Assert.Equal("matching.ride-requested", message.RoutingKey);
        Assert.Equal(RabbitTopologyV1.CommandsExchange, message.Exchange);

        var payload = JsonSerializer.Deserialize<JsonElement>(message.Payload);
        Assert.Equal(tripId, payload.GetProperty("tripId").GetGuid());
        Assert.Equal(1, payload.GetProperty("matchingRound").GetInt32());
        Assert.InRange(payload.GetProperty("pickupLatitude").GetDouble(), 10.0, 11.0);
    }

    [Fact]
    public async Task Authority_grants_only_the_exact_live_released_window()
    {
        var (tripId, _, lineage, _) = await RescuedAsync();
        await using var db = new TripDbContext(Options);
        var admission = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        var old = new TripReplacementAttempt(tripId, 0, 0, lineage.DriverId, lineage.Reservation, 1);
        var request = new TripReplacementRequest(old, 1, admission.SourceOperationId, admission.TripVersion);
        var releasedAt = new DateTime(2026, 10, 25, 0, 5, 0, DateTimeKind.Utc);
        var service = new TripReplacementAuthorityService(Options,
            new Evidence(new("HistoricallyReleased", lineage.DriverId, tripId, lineage.Reservation, releasedAt, null)));

        var granted = await service.CheckAsync(request, default);
        Assert.True(granted.Permitted);
        Assert.Equal(request, granted.Permission!.Request);
        Assert.Equal(old, granted.Permission.Cleanup.Identity);
        Assert.Equal(releasedAt, granted.Permission.Cleanup.ReleasedAt);

        var wrongSource = request with { SourceOperationId = Guid.NewGuid() };
        Assert.Equal("replacement-lineage-mismatch", (await service.CheckAsync(wrongSource, default)).Reason);

        var wrongRound = request with { NewMatchingRound = 2 };
        Assert.Equal("replacement-lineage-mismatch", (await service.CheckAsync(wrongRound, default)).Reason);

        var wrongDriver = request with
        {
            SupersededAttempt = old with { DriverId = "driver-foreign" }
        };
        Assert.Equal("replacement-lineage-mismatch", (await service.CheckAsync(wrongDriver, default)).Reason);

        var wrongVersion = request with { TripAuthorityVersion = request.TripAuthorityVersion + 1 };
        Assert.Equal("replacement-lineage-mismatch", (await service.CheckAsync(wrongVersion, default)).Reason);

        var otherEvidence = new TripReplacementAuthorityService(Options,
            new Evidence(new("CurrentlyOwned", lineage.DriverId, tripId, lineage.Reservation, null,
                "driver-still-owns")));
        Assert.False((await otherEvidence.CheckAsync(request, default)).Permitted);
    }

    [Fact]
    public async Task Cancellation_revokes_the_admission_and_denies_late_permission()
    {
        var (tripId, riderId, lineage, _) = await RescuedAsync();
        await using (var db = new TripDbContext(Options))
        {
            var admission = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
            var current = await LoadAsync(tripId);
            var cancel = await new CancelTripHandler(Options).HandleAsync(tripId, riderId, current.Version);
            Assert.Equal(CancelTripStatus.Cancelled, cancel.Status);

            var revoked = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
            Assert.NotNull(revoked.RevokedAt);
            Assert.Equal("trip-cancelled", revoked.RevokedReason);

            var old = new TripReplacementAttempt(tripId, 0, 0, lineage.DriverId, lineage.Reservation, 1);
            var request = new TripReplacementRequest(old, 1, admission.SourceOperationId, admission.TripVersion);
            var service = new TripReplacementAuthorityService(Options,
                new Evidence(new("HistoricallyReleased", lineage.DriverId, tripId, lineage.Reservation,
                    T0.AddMinutes(1), null)));
            Assert.Equal("replacement-revoked", (await service.CheckAsync(request, default)).Reason);
        }
    }

    [Fact]
    public async Task Replacement_reservation_revokes_the_admission()
    {
        var (tripId, _, _, _) = await RescuedAsync();
        var current = await LoadAsync(tripId);

        var outcome = await new RecordDriverReservationHandler(Options).HandleAsync(
            new RecordDriverReservationCommand(tripId, "driver-replacement-b", Guid.NewGuid(), 1,
                current.Version), default);
        Assert.Equal(RecordDriverReservationStatus.Applied, outcome.Status);

        await using var db = new TripDbContext(Options);
        var admission = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        Assert.NotNull(admission.RevokedAt);
        Assert.Equal("replacement-reserved", admission.RevokedReason);
    }

    [Fact]
    public async Task Unconfirmed_release_or_assignment_window_cannot_authorize()
    {
        var (tripId, _, lineage, _) = await RescuedAsync();
        await using var db = new TripDbContext(Options);
        var admission = await db.ReplacementAdmissions.AsNoTracking().SingleAsync(x => x.TripId == tripId);
        var old = new TripReplacementAttempt(tripId, 0, 0, lineage.DriverId, lineage.Reservation, 1);
        var request = new TripReplacementRequest(old, 1, admission.SourceOperationId, admission.TripVersion);
        var service = new TripReplacementAuthorityService(Options,
            new Evidence(new("HistoricallyReleased", lineage.DriverId, tripId, lineage.Reservation,
                T0.AddMinutes(1), null)));

        var release = await db.CleanupIntents.SingleAsync(x =>
            x.TripId == tripId && x.Kind == "ReleaseReservation" &&
            x.Identity == lineage.Reservation.ToString("D"));
        release.ConfirmedAt = null;
        await db.SaveChangesAsync();
        Assert.Equal("release-not-confirmed", (await service.CheckAsync(request, default)).Reason);

        await using var second = new TripDbContext(Options);
        var row = await second.Trips.SingleAsync(x => x.TripId == tripId);
        var assigned = TripMapper.ToDomain(row);
        assigned.RecordDriverReservation("driver-replacement-b", Guid.NewGuid(), 1, T0.AddMinutes(2));
        TripMapper.ApplyToRecord(assigned, row);
        await second.SaveChangesAsync();
        Assert.Equal("trip-not-awaiting-replacement", (await service.CheckAsync(request, default)).Reason);
    }
}
