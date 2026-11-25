using Microsoft.AspNetCore.DataProtection;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Tests.Integration;

namespace Trip.Tests.Reliability;

// W13/W14 Ride Rescue and PickupChallenge reliability on real PostgreSQL:
// rescue keeps the same Trip and frozen fare, revokes the old pickup context,
// and the superseded assignment can never start a later round. PIN
// verification is attempt-bounded, replay-canonical and start-gated.
[Collection(TripDatabaseCollection.Name)]
public sealed class RescuePickupChallengeReliabilityTests(TripPostgresFixture fixture)
{
    private static readonly DateTime Now = new(2026, 11, 25, 10, 0, 0, DateTimeKind.Utc);
    private const string DriverA = "driver-reliability-rescue-a";
    private const string DriverB = "driver-reliability-rescue-b";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-5555-4555-8555-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-6666-4666-8666-bbbbbbbbbbbb");

    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(fixture.ConnectionString).Options;

    private sealed record Reserved(Guid TripId, string RiderId, string DriverId, Guid ReservationId, Guid ChallengeId);

    [Fact]
    public async Task Rescue_keeps_trip_and_fare_revokes_old_challenge_and_fences_old_start()
    {
        var protector = new PickupPinProtector(new EphemeralDataProtectionProvider());
        var reserved = await SeedReservedAsync(protector);
        var acceptedVersion = await AcceptAsync(reserved);
        var originalFare = await FareAsync(reserved.TripId);

        var rescue = await new RescueTripHandler(Options).HandleAsync(
            reserved.TripId, reserved.DriverId, acceptedVersion,
            reserved.ReservationId, 0, Now.AddMinutes(2));
        Assert.Equal(RescueTripStatus.Applied, rescue.Status);

        var recovering = rescue.Snapshot!;
        Assert.Equal(reserved.TripId, recovering.TripId);
        Assert.Equal(TripState.Recovering, recovering.State);
        Assert.Equal(0, recovering.MatchingRound);
        Assert.Equal(reserved.DriverId, recovering.AssignedDriverId);
        Assert.Equal(reserved.ReservationId, recovering.ReservationId);
        Assert.Equal(1, recovering.RescueCount);
        Assert.NotNull(recovering.PickupContextRevokedAt);
        Assert.Null(recovering.CurrentPickupChallengeId);
        Assert.Equal(originalFare, Fare(recovering));

        await using (var db = new TripDbContext(Options))
        {
            var challenge = await db.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == reserved.ChallengeId);
            Assert.Equal(TripPickupChallenge.Revoked, challenge.State);
            Assert.NotNull(challenge.RevokedAt);

            var pointer = await db.Trips.AsNoTracking()
                .Where(x => x.TripId == reserved.TripId)
                .Select(x => x.CurrentPickupChallengeId)
                .SingleAsync();
            Assert.Null(pointer);
        }

        // Conclusive old-release evidence opens the replacement round; the
        // same Trip and frozen fare survive.
        await using (var db = new TripDbContext(Options))
        {
            var repository = new TripRepository(db);
            var trip = (await repository.GetAsync(reserved.TripId))!;
            Assert.True(trip.ConcludeRescueRelease(reserved.DriverId, reserved.ReservationId, 0,
                Now.AddMinutes(3)));
            await repository.SaveAsync(trip);
        }

        await using (var db = new TripDbContext(Options))
        {
            var repository = new TripRepository(db);
            var replacement = (await repository.GetAsync(reserved.TripId))!;
            Assert.Equal(TripState.Matching, replacement.State);
            Assert.Equal(1, replacement.MatchingRound);
            Assert.Null(replacement.AssignedDriverId);
            Assert.Equal(originalFare, Fare(replacement));

            Assert.True(replacement.RecordDriverReservation(DriverB, ResB, 1, Now.AddMinutes(4)));
            Assert.True(replacement.RecordDriverAccepted(DriverB, ResB, 1, Now.AddMinutes(5)));
            Assert.True(replacement.MarkPaymentAuthorized(DriverB, ResB, 1,
                "reliability-rescue-pay", Now.AddMinutes(6)));

            // The old assignment cannot start after the round advanced; the
            // replacement assignment can.
            Assert.Throws<InvalidOperationException>(() =>
                replacement.StartTrip(reserved.DriverId, reserved.ReservationId, 0, Now.AddMinutes(7)));
            Assert.True(replacement.StartTrip(DriverB, ResB, 1, Now.AddMinutes(7)));
            await repository.SaveAsync(replacement);
        }

        await using (var verify = new TripDbContext(Options))
        {
            var final = (await new TripRepository(verify).GetAsync(reserved.TripId))!;
            Assert.Equal(TripState.InProgress, final.State);
            Assert.Equal(1, final.MatchingRound);
            Assert.Equal(DriverB, final.AssignedDriverId);
            Assert.Equal(ResB, final.ReservationId);
            Assert.Equal(originalFare, Fare(final));
        }
    }

    [Fact]
    public async Task Pickup_challenge_rejects_wrong_pin_replays_canonical_success_and_blocks_expired_or_revoked_start()
    {
        var protector = new PickupPinProtector(new EphemeralDataProtectionProvider());
        var service = new PickupChallengeService(Options, protector);
        var reserved = await SeedReservedAsync(protector);

        // The server-generated PIN is read through the authenticated Rider
        // path; the negative case is guaranteed different, not random.
        var pinRead = await service.GetRiderPinAsync(reserved.TripId, reserved.RiderId, Now.AddMinutes(1));
        Assert.Equal(PickupPinReadStatus.Found, pinRead.Status);
        var pin = pinRead.Pin!;
        var wrongPin = (pin[0] == '0' ? '1' : '0') + pin[1..];

        var wrong = await service.VerifyAsync(reserved.TripId, reserved.DriverId,
            reserved.ChallengeId, wrongPin, Now.AddMinutes(1));
        Assert.Equal(PickupVerifyStatus.InvalidPin, wrong.Status);

        var correct = await service.VerifyAsync(reserved.TripId, reserved.DriverId,
            reserved.ChallengeId, pin, Now.AddMinutes(2));
        Assert.Equal(PickupVerifyStatus.Verified, correct.Status);

        var replay = await service.VerifyAsync(reserved.TripId, reserved.DriverId,
            reserved.ChallengeId, pin, Now.AddMinutes(3));
        Assert.Equal(PickupVerifyStatus.ReplayVerified, replay.Status);

        await using (var db = new TripDbContext(Options))
        {
            var challenge = await db.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == reserved.ChallengeId);
            Assert.Equal(TripPickupChallenge.Verified, challenge.State);
            Assert.NotNull(challenge.VerifiedAt);
        }

        await using (var db = new TripDbContext(Options))
        {
            var record = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == reserved.TripId);
            Assert.True(await service.IsCurrentVerifiedAsync(record, Now.AddMinutes(4)));
            // A verified challenge past its expiry cannot authorize Start.
            Assert.False(await service.IsCurrentVerifiedAsync(record, Now.AddMinutes(31)));
        }

        // Canonical revocation clears the Trip pointer and blocks Start.
        await using (var db = new TripDbContext(Options))
        {
            var repository = new TripRepository(db);
            var trip = (await repository.GetAsync(reserved.TripId))!;
            PickupChallengeService.RevokeCurrent(db, trip, Now.AddMinutes(5));
            await repository.SaveAsync(trip);
        }

        await using (var db = new TripDbContext(Options))
        {
            Assert.Equal(TripPickupChallenge.Revoked, (await db.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == reserved.ChallengeId)).State);
            var record = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == reserved.TripId);
            Assert.False(await service.IsCurrentVerifiedAsync(record, Now.AddMinutes(6)));
        }

        // An unverified challenge that expires cannot verify or start.
        var expired = await SeedReservedAsync(protector);
        var expiredPinRead = await service.GetRiderPinAsync(expired.TripId, expired.RiderId,
            Now.AddMinutes(1));
        Assert.Equal(PickupPinReadStatus.Found, expiredPinRead.Status);
        var expiredResult = await service.VerifyAsync(expired.TripId, expired.DriverId,
            expired.ChallengeId, expiredPinRead.Pin!, Now.AddMinutes(31));
        Assert.Equal(PickupVerifyStatus.Expired, expiredResult.Status);

        await using (var db = new TripDbContext(Options))
        {
            Assert.Equal(TripPickupChallenge.Expired, (await db.PickupChallenges.AsNoTracking()
                .SingleAsync(x => x.ChallengeId == expired.ChallengeId)).State);
            var record = await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == expired.TripId);
            Assert.False(await service.IsCurrentVerifiedAsync(record, Now.AddMinutes(32)));
        }
    }

    private async Task<Reserved> SeedReservedAsync(PickupPinProtector protector)
    {
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(),
            "rider-reliability-" + Guid.NewGuid().ToString("N"),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);

        await using (var db = new TripDbContext(Options))
        {
            await db.Database.MigrateAsync();
            await new TripRepository(db).AddAsync(trip);
        }

        var result = await new RecordDriverReservationHandler(Options, protector).HandleAsync(
            new RecordDriverReservationCommand(trip.TripId, DriverA, ResA, 0, trip.Version),
            Now, default);
        Assert.Equal(RecordDriverReservationStatus.Applied, result.Status);

        await using var verify = new TripDbContext(Options);
        var challengeId = await verify.PickupChallenges.AsNoTracking()
            .Where(x => x.TripId == trip.TripId)
            .Select(x => x.ChallengeId)
            .SingleAsync();
        return new Reserved(trip.TripId, trip.RiderId, DriverA, ResA, challengeId);
    }

    private async Task<long> AcceptAsync(Reserved reserved)
    {
        await using var db = new TripDbContext(Options);
        var repository = new TripRepository(db);
        var trip = (await repository.GetAsync(reserved.TripId))!;
        Assert.True(trip.RecordDriverAccepted(reserved.DriverId, reserved.ReservationId, 0,
            Now.AddMinutes(1)));
        await repository.SaveAsync(trip);
        return trip.Version;
    }

    private async Task<(long AmountMinor, string Currency, string PriceVersion, DateTime FrozenAt)> FareAsync(
        Guid tripId)
    {
        await using var db = new TripDbContext(Options);
        return Fare((await new TripRepository(db).GetAsync(tripId))!);
    }

    private static (long AmountMinor, string Currency, string PriceVersion, DateTime FrozenAt) Fare(
        Trip.Domain.Trip trip) =>
        (trip.Fare.AmountMinor, trip.Fare.Currency, trip.Fare.PriceVersion, trip.Fare.FrozenAt);
}
