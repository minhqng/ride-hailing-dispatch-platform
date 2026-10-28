using System.Text.Json;
using System.Security.Cryptography;
using System.Text;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

// W11 Ride Rescue proof on real PostgreSQL (docs/01 §4.5 RHI-026/027/028,
// §6.9; docs/05A §15.4 A-W11-M10..M11). One Trip and one frozen fare survive
// the superseded assignment; the newer matching round opens only after the
// exact old release (and, when authorized, exact void) is conclusive.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripRescueIntegrationTests(TripPostgresFixture fixture)
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static readonly DateTime Now = new(2026, 10, 25, 0, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    private static MessageEnvelopeV1<JsonElement> DriverMessage(string type,
        TripIntegrationFact fact, long version) => new(Guid.NewGuid(), type, 1,
        DateTimeOffset.UtcNow, "rescue-flow", "rescue-cause", fact.DriverId!, version,
        // The delivered W10 acceptance contract requires the business
        // OperationId on DriverAccepted facts.
        JsonSerializer.SerializeToElement(
            type == "DriverAccepted" && fact.OperationId is null
                ? fact with { OperationId = Guid.NewGuid() }
                : fact, Web));

    // PaymentEventV1 requires messageId == envelope.MessageId. Build the
    // envelope first, then embed its id so the workflow's exact-identity check
    // exercises the real C contract instead of a permissive stub.
    private static MessageEnvelopeV1<JsonElement> Payment(string type, Guid tripId,
        Guid operationId, string operationKey, string status, long amountMinor = 185000)
    {
        var messageId = Guid.NewGuid();
        var payload = JsonSerializer.SerializeToElement(new
        {
            messageId,
            messageType = type,
            schemaVersion = 1,
            tripId,
            operationId,
            operationKey,
            paymentStatus = status,
            amountMinor,
            currency = "VND",
            occurredAt = DateTimeOffset.UtcNow
        }, Web);
        return new(messageId, type, 1, DateTimeOffset.UtcNow,
            "rescue-flow", "rescue-cause", operationId.ToString("D"), null, payload);
    }

    // MatchingFailed requires the B-W09 result-identity binding: the payload's
    // ResultIdentity is the event MessageId and WorkflowVersion is the envelope
    // AggregateVersion. A malformed payload is rejected before any mutation.
    private static MessageEnvelopeV1<JsonElement> MatchingFailed(Guid tripId, int round)
    {
        var messageId = Guid.NewGuid();
        var payload = JsonSerializer.SerializeToElement(new
        {
            TripId = tripId,
            MatchingRound = round,
            ResultIdentity = messageId,
            WorkflowVersion = 1L
        }, Web);
        return new(messageId, "MatchingFailed", 1, DateTimeOffset.UtcNow,
            "rescue-flow", "rescue-cause", tripId.ToString("D"), 1, payload);
    }

    private sealed record Lineage(string DriverId, Guid Reservation, int Round, string AuthKey);

    private async Task<(Trip.Domain.Trip Trip, Lineage Lineage)> AcceptedAsync(
        bool authorize)
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-rescue-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);
        await new TripRepository(db).AddAsync(trip);

        var lineage = new Lineage("driver-rescue-a-" + Guid.NewGuid().ToString("N")[..8],
            Guid.NewGuid(), 0, TripWorkflow.OperationKey(trip.TripId, "authorize", 0));
        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(DriverMessage("DriverReserved",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 1), default);
        await handler.HandleAsync(DriverMessage("DriverAccepted",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 2), default);

        if (authorize)
        {
            await handler.HandleAsync(Payment("PaymentAuthorized", trip.TripId,
                Guid.NewGuid(), lineage.AuthKey, "AUTHORIZED"), default);
        }

        await using var verify = new TripDbContext(Options);
        return (TripMapper.ToDomain(await verify.Trips.AsNoTracking()
            .SingleAsync(x => x.TripId == trip.TripId)), lineage);
    }

    private async Task<RescueTripResult> RescueAsync(Guid tripId, string driverId,
        long? expectedVersion = null, FaultPointProvider? faults = null,
        Guid? expectedReservationId = null, int? expectedMatchingRound = null)
    {
        var current = await TripAsync(tripId);
        return await new RescueTripHandler(Options).HandleAsync(
            tripId, driverId, expectedVersion,
            expectedReservationId ?? current.ReservationId,
            expectedMatchingRound ?? current.MatchingRound,
            Now.AddMinutes(1), default, faults);
    }

    private async Task<Trip.Domain.Trip> TripAsync(Guid tripId)
    {
        await using var db = new TripDbContext(Options);
        return TripMapper.ToDomain(await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId));
    }

    private async Task<List<TripSaga>> SagasAsync(Guid tripId)
    {
        await using var db = new TripDbContext(Options);
        return await db.Sagas.AsNoTracking().Where(x => x.TripId == tripId)
            .OrderBy(x => x.MatchingRound).ToListAsync();
    }

    [Fact]
    public async Task Authorized_rescue_reuses_one_trip_payment_effect_and_opens_new_round_after_release()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        var fare = (trip.Fare.AmountMinor, trip.Fare.Currency, trip.Fare.PriceVersion, trip.Fare.FrozenAt);

        var rescue = await RescueAsync(trip.TripId, lineage.DriverId, trip.Version);
        Assert.Equal(RescueTripStatus.Applied, rescue.Status);
        Assert.Equal(TripState.Recovering, rescue.Snapshot!.State);
        Assert.Equal(trip.TripId, rescue.Snapshot.TripId);
        Assert.Equal(lineage.DriverId, rescue.Snapshot.AssignedDriverId);
        Assert.Equal(lineage.Reservation, rescue.Snapshot.ReservationId);
        Assert.Equal(0, rescue.Snapshot.MatchingRound);
        Assert.Equal(1, rescue.Snapshot.RescueCount);
        Assert.NotNull(rescue.Snapshot.PickupContextRevokedAt);

        await using (var db = new TripDbContext(Options))
        {
            var release = await db.CleanupIntents.SingleAsync(x =>
                x.TripId == trip.TripId && x.Kind == "ReleaseReservation");
            Assert.Equal(lineage.Reservation.ToString("D"), release.Identity);
            Assert.Equal(lineage.DriverId, release.DriverId);
            Assert.Equal(lineage.Round, release.MatchingRound);
            Assert.Null(release.ConfirmedAt);

            Assert.Empty(await db.CleanupIntents.Where(x =>
                x.TripId == trip.TripId && x.Kind == "VoidAuthorization").ToListAsync());

            // W10 release authority: the durable cleanup intent is the
            // obligation; no unroutable driver.release command is produced.
            Assert.Empty(await db.Outbox.Where(x =>
                x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver").ToListAsync());

            Assert.Single(await db.Outbox.Where(x =>
                x.AggregateId == trip.TripId && x.MessageType == "AuthorizePayment").ToListAsync());
            Assert.Empty(await db.Outbox.Where(x =>
                x.AggregateId == trip.TripId && x.MessageType == "VoidPayment").ToListAsync());
        }

        var handler = new TripMessageHandler(Options);
        // The old authorization is the single logical Trip effect; exact
        // reservation release completes rescue without a void/re-authorization.
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var recovered = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, recovered.State);
        Assert.Equal(1, recovered.MatchingRound);
        Assert.Null(recovered.AssignedDriverId);
        Assert.Null(recovered.ReservationId);
        Assert.True(recovered.IsPaymentAuthorized);
        Assert.Equal(lineage.AuthKey, recovered.PaymentOperationKey);
        Assert.Null(recovered.PickupContextRevokedAt);
        Assert.Equal(1, recovered.RescueCount);
        Assert.Equal(fare, (recovered.Fare.AmountMinor, recovered.Fare.Currency,
            recovered.Fare.PriceVersion, recovered.Fare.FrozenAt));

        var oldSaga = (await SagasAsync(trip.TripId)).Single();
        Assert.Equal("RESCUED", oldSaga.CurrentStep);
        Assert.Equal("SUCCEEDED", oldSaga.Status);

        // Replacement Driver B becomes current in the SAME Trip and round 1.
        var replacement = new Lineage("driver-rescue-b-" + Guid.NewGuid().ToString("N")[..8],
            Guid.NewGuid(), 1, TripWorkflow.OperationKey(trip.TripId, "authorize", 1));
        await handler.HandleAsync(DriverMessage("DriverReserved",
            new(trip.TripId, replacement.Round, replacement.DriverId, replacement.Reservation), 1), default);
        await handler.HandleAsync(DriverMessage("DriverAccepted",
            new(trip.TripId, replacement.Round, replacement.DriverId, replacement.Reservation), 2), default);

        var ready = await TripAsync(trip.TripId);
        Assert.Equal(TripState.ReadyToStart, ready.State);
        Assert.Equal(1, ready.MatchingRound);
        Assert.Equal(replacement.DriverId, ready.AssignedDriverId);
        Assert.Equal(replacement.Reservation, ready.ReservationId);
        Assert.Equal(trip.TripId, ready.TripId);
        Assert.Equal(fare, (ready.Fare.AmountMinor, ready.Fare.Currency,
            ready.Fare.PriceVersion, ready.Fare.FrozenAt));

        var sagas = await SagasAsync(trip.TripId);
        Assert.Equal(2, sagas.Count);
        Assert.Equal(1, sagas[1].MatchingRound);
        Assert.Equal(replacement.DriverId, sagas[1].DriverId);
        Assert.Equal(replacement.Reservation, sagas[1].ReservationId);
        Assert.Equal(replacement.AuthKey, sagas[1].AuthorizationKey);
        Assert.Equal("READY_TO_START", sagas[1].CurrentStep);
        Assert.Equal(lineage.AuthKey, replacement.AuthKey);
        await using var finalDb = new TripDbContext(Options);
        Assert.Single(await finalDb.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "AuthorizePayment").ToListAsync());
        Assert.Empty(await finalDb.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "VoidPayment").ToListAsync());
        await SaveEvidenceAsync(trip, lineage, replacement, ready);
    }

    private static async Task SaveEvidenceAsync(
        Trip.Domain.Trip original,
        Lineage oldAssignment,
        Lineage replacement,
        Trip.Domain.Trip finalTrip)
    {
        var backendDirectory = new DirectoryInfo(AppContext.BaseDirectory);
        while (backendDirectory is not null &&
               !File.Exists(Path.Combine(backendDirectory.FullName, "RideHailing.Backend.slnx")))
            backendDirectory = backendDirectory.Parent;
        Assert.NotNull(backendDirectory);

        var fareCanonical = string.Join('|',
            $"amountMinor={finalTrip.Fare.AmountMinor}",
            $"currency={finalTrip.Fare.Currency}",
            $"priceVersion={finalTrip.Fare.PriceVersion}",
            $"frozenAtUtc={finalTrip.Fare.FrozenAt:O}");
        var fareHash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(fareCanonical)))
            .ToLowerInvariant();
        var evidence = new
        {
            tripId = original.TripId,
            oldReservationId = oldAssignment.Reservation,
            newReservationId = replacement.Reservation,
            oldMatchingRound = oldAssignment.Round,
            newMatchingRound = replacement.Round,
            fareCanonical,
            fareSha256 = fareHash,
            fare = new
            {
                amountMinor = finalTrip.Fare.AmountMinor,
                currency = finalTrip.Fare.Currency,
                priceVersion = finalTrip.Fare.PriceVersion,
                frozenAtUtc = finalTrip.Fare.FrozenAt
            },
            finalTrip = new
            {
                finalTrip.TripId,
                state = TripStateRules.ToCanonicalName(finalTrip.State),
                finalTrip.MatchingRound,
                finalTrip.AssignedDriverId,
                finalTrip.ReservationId,
                finalTrip.IsPaymentAuthorized,
                finalTrip.PaymentOperationKey,
                finalTrip.RescueCount
            }
        };

        var resultsDirectory = Path.Combine(backendDirectory!.FullName, "TestResults");
        Directory.CreateDirectory(resultsDirectory);
        var path = Path.Combine(resultsDirectory,
            $"w11-ride-rescue-evidence-{original.TripId:N}.json");
        await File.WriteAllTextAsync(path,
            JsonSerializer.Serialize(evidence, new JsonSerializerOptions(JsonSerializerDefaults.Web)
            {
                WriteIndented = true
            }));
        Assert.True(File.Exists(path));
    }

    [Fact]
    public async Task Unknown_release_keeps_recovering_and_never_opens_the_next_round()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: false);

        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);

        // A foreign/old release identity settles only its own cleanup evidence;
        // it must not conclude this rescue.
        await new TripMessageHandler(Options).HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, "driver-foreign", Guid.NewGuid()), 3), default);

        var stillRecovering = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, stillRecovering.State);
        Assert.Equal(0, stillRecovering.MatchingRound);
        Assert.Equal(lineage.Reservation, stillRecovering.ReservationId);

        // Restart recovery only makes the unknown outcome observable; it never
        // guesses a release or advances the round.
        await using (var db = new TripDbContext(Options))
        {
            await db.Sagas.Where(x => x.TripId == trip.TripId)
                .ExecuteUpdateAsync(s => s
                    .SetProperty(x => x.DeadlineAt, (DateTime?)Now)
                    .SetProperty(x => x.Status, "PENDING"));
        }
        await new TripWorkflowRecovery(Options).MarkOverdueAsync(Now.AddMinutes(5));
        var reviewed = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, reviewed.State);
        Assert.Equal(0, reviewed.MatchingRound);
        // The bounded wait becomes durable, observable review.
        Assert.Equal("REQUIRES_REVIEW", (await SagasAsync(trip.TripId)).Single().Status);

        // Exact release is reconciled, but the superseded authorization outcome
        // is still UNKNOWN: the Trip must remain RECOVERING with round 0.
        await new TripMessageHandler(Options).HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var released = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, released.State);
        Assert.Equal(0, released.MatchingRound);
        Assert.Equal(lineage.Reservation, released.ReservationId);
        // Reconciling the exact release must not hide the still-UNKNOWN
        // authorization outcome.
        Assert.Equal("REQUIRES_REVIEW", (await SagasAsync(trip.TripId)).Single().Status);

        // A definitive authorization failure is terminal for this Trip; never
        // open another round that would authorize the same logical effect again.
        await new TripMessageHandler(Options).HandleAsync(Payment("PaymentAuthorizationFailed",
            trip.TripId, Guid.NewGuid(), lineage.AuthKey, "AUTH_FAILED"), default);
        var recovered = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, recovered.State);
        Assert.Equal(0, recovered.MatchingRound);
        Assert.Equal(lineage.DriverId, recovered.AssignedDriverId);
        await using (var db = new TripDbContext(Options))
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
                x.MessageType == "AuthorizePayment").ToListAsync());
    }

    [Fact]
    public async Task Authorization_success_after_release_opens_new_round_without_second_payment_command()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: false);
        var handler = new TripMessageHandler(Options);
        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);

        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var awaitingPayment = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, awaitingPayment.State);
        Assert.Equal(0, awaitingPayment.MatchingRound);

        await handler.HandleAsync(Payment("PaymentAuthorized", trip.TripId,
            Guid.NewGuid(), lineage.AuthKey, "AUTHORIZED"), default);

        var recovered = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, recovered.State);
        Assert.Equal(1, recovered.MatchingRound);
        Assert.True(recovered.IsPaymentAuthorized);
        Assert.Equal(lineage.AuthKey, recovered.PaymentOperationKey);
        await using var db = new TripDbContext(Options);
        Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "AuthorizePayment").ToListAsync());
        Assert.Empty(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
            x.MessageType == "VoidPayment").ToListAsync());
    }

    [Fact]
    public async Task Rider_cancel_during_replacement_matching_stays_rehydratable_and_voids_the_retained_authorization()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        var handler = new TripMessageHandler(Options);
        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);

        var matching = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, matching.State);
        Assert.Equal(1, matching.MatchingRound);
        Assert.True(matching.IsPaymentAuthorized);
        Assert.Null(matching.AssignedDriverId);

        var cancelled = await new CancelTripHandler(Options).HandleAsync(
            trip.TripId, trip.RiderId, matching.Version);
        Assert.Equal(CancelTripStatus.Cancelled, cancelled.Status);

        // The retained Trip-level authorization with no assignment is legal in
        // the rescue terminal state: canonical reads and recovery must
        // rehydrate it instead of failing closed on every access.
        var reread = await new CommittedRideReader(Options).GetTripAsync(trip.TripId, default);
        Assert.NotNull(reread);
        Assert.Equal(TripState.Cancelled, reread!.State);
        Assert.Equal(1, reread.RescueCount);
        Assert.True(reread.IsPaymentAuthorized);
        Assert.Null(reread.AssignedDriverId);

        await using (var db = new TripDbContext(Options))
        {
            var voidIntent = await db.CleanupIntents.SingleAsync(x =>
                x.TripId == trip.TripId && x.Kind == "VoidAuthorization");
            Assert.Equal(lineage.AuthKey, voidIntent.Identity);
            Assert.Null(voidIntent.ConfirmedAt);
        }

        await handler.HandleAsync(Payment("PaymentVoided", trip.TripId, Guid.NewGuid(),
            TripWorkflow.VoidOperationKey(lineage.AuthKey), "VOIDED"), default);
        var saga = Assert.Single(await SagasAsync(trip.TripId));
        Assert.Equal("CANCELLED", saga.CurrentStep);
        Assert.Equal("COMPENSATED", saga.Status);
    }

    [Fact]
    public async Task Replacement_matching_exhaustion_cancels_as_rescue_no_driver_and_voids_one_authorization()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        var handler = new TripMessageHandler(Options);
        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);

        var matching = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, matching.State);
        Assert.Equal(1, matching.MatchingRound);
        Assert.True(matching.IsPaymentAuthorized);
        Assert.Null(matching.AssignedDriverId);

        var failed = MatchingFailed(trip.TripId, matching.MatchingRound);
        await handler.HandleAsync(failed, default);

        var cancelled = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Cancelled, cancelled.State);
        Assert.Equal(TripCancellationReason.RescueNoDriver, cancelled.CancellationReason);
        Assert.True(cancelled.IsPaymentAuthorized);
        Assert.Null(cancelled.AssignedDriverId);
        Assert.Null(cancelled.ReservationId);

        await using (var db = new TripDbContext(Options))
        {
            var voidIntent = await db.CleanupIntents.SingleAsync(x =>
                x.TripId == trip.TripId && x.Kind == "VoidAuthorization");
            Assert.Equal(lineage.AuthKey, voidIntent.Identity);
            Assert.Null(voidIntent.ConfirmedAt);
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
                x.MessageType == "VoidPayment").ToListAsync());
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
                x.MessageType == "AuthorizePayment").ToListAsync());

            var saga = await db.Sagas.SingleAsync(x => x.TripId == trip.TripId);
            Assert.Equal(TripCancellationReason.RescueNoDriver, saga.FailureCode);
            Assert.Equal("PAYMENT_VOID_PENDING", saga.CurrentStep);
        }

        // Duplicate MatchingFailed is deduplicated by message identity and
        // cannot mutate the terminal Trip again.
        var version = cancelled.Version;
        await handler.HandleAsync(failed, default);
        Assert.Equal(version, (await TripAsync(trip.TripId)).Version);

        await handler.HandleAsync(Payment("PaymentVoided", trip.TripId, Guid.NewGuid(),
            TripWorkflow.VoidOperationKey(lineage.AuthKey), "VOIDED"), default);
        var compensated = Assert.Single(await SagasAsync(trip.TripId));
        Assert.Equal("CANCELLED", compensated.CurrentStep);
        Assert.Equal("COMPENSATED", compensated.Status);
    }

    [Fact]
    public async Task Rider_cancel_during_rescue_completes_release_then_voids_one_trip_authorization()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);

        var cancelled = await new CancelTripHandler(Options).HandleAsync(
            trip.TripId, trip.RiderId, (await TripAsync(trip.TripId)).Version);
        Assert.Equal(CancelTripStatus.Cancelled, cancelled.Status);
        Assert.Equal(TripState.Cancelled, cancelled.Snapshot!.State);

        await using (var db = new TripDbContext(Options))
        {
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
                x.MessageType == "VoidPayment").ToListAsync());
            Assert.Single(await db.Outbox.Where(x => x.AggregateId == trip.TripId &&
                x.MessageType == "AuthorizePayment").ToListAsync());
        }

        var handler = new TripMessageHandler(Options);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var voidKey = TripWorkflow.VoidOperationKey(lineage.AuthKey);
        await handler.HandleAsync(Payment("PaymentVoided", trip.TripId,
            Guid.NewGuid(), voidKey, "VOIDED"), default);

        Assert.Equal(TripState.Cancelled, (await TripAsync(trip.TripId)).State);
        var saga = Assert.Single(await SagasAsync(trip.TripId));
        Assert.Equal("CANCELLED", saga.CurrentStep);
        Assert.Equal("COMPENSATED", saga.Status);
    }

    [Fact]
    public async Task Legacy_trip_without_a_saga_rescues_without_authorizing_a_new_payment()
    {
        // A Trip that reached DRIVER_ACCEPTED before Saga persistence existed
        // has durable assignment truth but no workflow row. Insert it directly
        // so the rescue is the first writer that has to adopt lineage.
        var legacy = Trip.Domain.Trip.Create(Guid.NewGuid(),
            "rider-rescue-legacy-" + Guid.NewGuid().ToString("N"),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);
        var driverId = "driver-rescue-legacy-" + Guid.NewGuid().ToString("N")[..8];
        var reservation = Guid.NewGuid();
        legacy.RecordDriverReservation(driverId, reservation, 0, Now);
        legacy.RecordDriverAccepted(driverId, reservation, 0, Now);

        await using (var db = new TripDbContext(Options))
        {
            await db.Database.MigrateAsync();
            db.Trips.Add(TripMapper.ToRecord(legacy));
            await db.SaveChangesAsync();
            Assert.Empty(await db.Sagas.Where(x => x.TripId == legacy.TripId).ToListAsync());
        }

        var rescue = await RescueAsync(legacy.TripId, driverId, legacy.Version);
        Assert.Equal(RescueTripStatus.Applied, rescue.Status);
        Assert.Equal(TripState.Recovering, rescue.Snapshot!.State);
        Assert.Equal(0, rescue.Snapshot.MatchingRound);

        await using (var db = new TripDbContext(Options))
        {
            // Adopting lineage must NOT issue a replacement authorization for the
            // superseded round; only the exact release obligation is created.
            Assert.Empty(await db.Outbox.Where(x =>
                x.AggregateId == legacy.TripId && x.MessageType == "AuthorizePayment").ToListAsync());
            Assert.Empty(await db.Outbox.Where(x =>
                x.AggregateId == legacy.TripId && x.MessageType == "ReleaseDriver").ToListAsync());
            var saga = await db.Sagas.AsNoTracking().SingleAsync(x => x.TripId == legacy.TripId);
            Assert.True(saga.RescueRequested);
            Assert.False(saga.AuthorizationResolved);
            Assert.Equal(TripWorkflow.OperationKey(legacy.TripId, "authorize", 0), saga.PendingOperationKey);
        }

        // Exact release is conclusive, but the historical authorization outcome
        // is still UNKNOWN: no newer round may open yet.
        await new TripMessageHandler(Options).HandleAsync(DriverMessage("DriverReservationReleased",
            new(legacy.TripId, 0, driverId, reservation), 4), default);
        var stillRecovering = await TripAsync(legacy.TripId);
        Assert.Equal(TripState.Recovering, stillRecovering.State);
        Assert.Equal(0, stillRecovering.MatchingRound);
        Assert.Equal(reservation, stillRecovering.ReservationId);

        // The deterministic historical authorization failure is terminal for
        // this Trip; another Driver must not produce a second authorization.
        await new TripMessageHandler(Options).HandleAsync(Payment("PaymentAuthorizationFailed",
            legacy.TripId, Guid.NewGuid(),
            TripWorkflow.OperationKey(legacy.TripId, "authorize", 0), "AUTH_FAILED"), default);
        var recovered = await TripAsync(legacy.TripId);
        Assert.Equal(TripState.Cancelled, recovered.State);
        Assert.Equal(0, recovered.MatchingRound);
        Assert.Equal(driverId, recovered.AssignedDriverId);
    }

    [Fact]
    public async Task Lost_rescue_response_is_durable_and_replay_does_not_start_a_second_cycle()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.TripAfterBusinessCommitBeforeResponse,
            TimeSpan.FromSeconds(20));

        var lostResponse = RescueAsync(trip.TripId, lineage.DriverId, trip.Version, faults);
        await barrier.Reached;
        // The state, Saga and exact release intent are already durable while
        // the caller has not received a response.
        var committed = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, committed.State);
        Assert.Equal(1, committed.RescueCount);
        await using (var db = new TripDbContext(Options))
        {
            Assert.Single(await db.CleanupIntents.Where(x =>
                x.TripId == trip.TripId && x.Kind == "ReleaseReservation").ToListAsync());
        }
        barrier.Continue();
        Assert.Equal(RescueTripStatus.Applied, (await lostResponse).Status);

        // The Driver retries the same command after the lost response.
        var replay = await RescueAsync(trip.TripId, lineage.DriverId, trip.Version);
        Assert.Equal(RescueTripStatus.Replay, replay.Status);
        var replayed = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, replayed.State);
        Assert.Equal(1, replayed.RescueCount);
        Assert.Equal(lineage.Reservation, replayed.ReservationId);
        await using (var db = new TripDbContext(Options))
        {
            Assert.Single(await db.CleanupIntents.Where(x =>
                x.TripId == trip.TripId && x.Kind == "ReleaseReservation").ToListAsync());
            Assert.Empty(await db.Outbox.Where(x =>
                x.AggregateId == trip.TripId && x.MessageType == "ReleaseDriver").ToListAsync());
        }
    }

    [Fact]
    public async Task Saga_persist_barrier_exposes_durable_rescue_before_dispatch()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: false);
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.SagaAfterPersistBeforeDispatch,
            TimeSpan.FromSeconds(20));

        var lostDispatch = RescueAsync(trip.TripId, lineage.DriverId, trip.Version, faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(10));

        // Trip + round-0 Saga + exact cleanup intent are already committed while
        // the process has not yet dispatched the compensation command.
        var committed = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Recovering, committed.State);
        Assert.Equal(1, committed.RescueCount);
        await using (var db = new TripDbContext(Options))
        {
            var saga = await db.Sagas.AsNoTracking().SingleAsync(x =>
                x.TripId == trip.TripId && x.MatchingRound == lineage.Round);
            Assert.True(saga.RescueRequested);
            Assert.False(saga.AuthorizationResolved);
            Assert.Single(await db.CleanupIntents.Where(x =>
                x.TripId == trip.TripId && x.Kind == "ReleaseReservation" &&
                x.Identity == lineage.Reservation.ToString("D")).ToListAsync());
        }

        barrier.Continue();
        Assert.Equal(RescueTripStatus.Applied, (await lostDispatch).Status);
    }

    [Fact]
    public async Task Stale_old_accept_reserve_and_release_cannot_advance_the_new_round()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: true);
        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);

        var handler = new TripMessageHandler(Options);
        // Existing Trip authorization remains valid; exact old release opens
        // round 1 without producing another authorization effect.
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 3), default);
        var recovered = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, recovered.State);
        Assert.Equal(1, recovered.MatchingRound);

        // Old round facts arriving after the round advanced are stale no-ops.
        await handler.HandleAsync(DriverMessage("DriverAccepted",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 4), default);
        await handler.HandleAsync(DriverMessage("DriverReserved",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 5), default);
        await handler.HandleAsync(DriverMessage("DriverReservationReleased",
            new(trip.TripId, lineage.Round, lineage.DriverId, lineage.Reservation), 6), default);

        var unchanged = await TripAsync(trip.TripId);
        Assert.Equal(TripState.Matching, unchanged.State);
        Assert.Equal(1, unchanged.MatchingRound);
        Assert.Null(unchanged.AssignedDriverId);
        Assert.Null(unchanged.ReservationId);
    }

    [Fact]
    public async Task Foreign_driver_or_illegal_state_rescue_is_rejected_without_mutation()
    {
        var (trip, lineage) = await AcceptedAsync(authorize: false);

        Assert.Equal(RescueTripStatus.Rejected,
            (await RescueAsync(trip.TripId, "driver-foreign")).Status);
        var untouched = await TripAsync(trip.TripId);
        Assert.Equal(TripState.DriverAccepted, untouched.State);
        Assert.Equal(0, untouched.RescueCount);

        Assert.Equal(RescueTripStatus.VersionConflict,
            (await RescueAsync(trip.TripId, lineage.DriverId, trip.Version + 99)).Status);

        Assert.Equal(RescueTripStatus.Applied,
            (await RescueAsync(trip.TripId, lineage.DriverId, trip.Version)).Status);
        // Same exact assignment, already RECOVERING: safe replay, no second
        // rescue cycle and no extra round.
        Assert.Equal(RescueTripStatus.Replay,
            (await RescueAsync(trip.TripId, lineage.DriverId)).Status);
    }
}
