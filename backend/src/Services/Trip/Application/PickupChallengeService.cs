using System.Security.Cryptography;
using System.Text;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Security;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public enum PickupPinReadStatus { Found, NotFound, Inactive, Expired, Revoked, Unavailable }
public sealed record PickupPinReadResult(PickupPinReadStatus Status, Guid? ChallengeId = null,
    string? Pin = null, DateTime? ExpiresAt = null, string? State = null);

public enum PickupVerifyStatus
{
    Verified, ReplayVerified, InvalidPin, Locked, Expired, Revoked,
    StaleAssignment, NotFound, Invalid, Unavailable
}
public sealed record PickupVerifyResult(PickupVerifyStatus Status, int RemainingAttempts = 0,
    TimeSpan? RetryAfter = null, Guid? ChallengeId = null);

/// <summary>
/// A-owned current-assignment PickupChallenge service. Verification and Start
/// share the Trip row lock; the challenge row carries attempts/expiry and is
/// never exposed through the shared Trip snapshot.
/// </summary>
public sealed class PickupChallengeService(DbContextOptions<TripDbContext> options,
    PickupPinProtector protector)
{
    private static readonly PickupPinAttemptPolicy Policy = PickupPinAttemptPolicy.Default;

    public async Task<PickupPinReadResult> GetRiderPinAsync(Guid tripId, string riderId,
        DateTime nowUtc, CancellationToken ct = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        await using var db = new TripDbContext(options);
        var trip = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == tripId, ct);
        if (trip is null || !string.Equals(trip.RiderId, riderId, StringComparison.Ordinal))
            return new(PickupPinReadStatus.NotFound);
        if (trip.State is not ("DRIVER_RESERVED" or "DRIVER_ACCEPTED" or "DRIVER_ARRIVED" or "READY_TO_START"))
            return new(PickupPinReadStatus.Inactive);
        if (trip.CurrentPickupChallengeId is not { } challengeId)
            return new(PickupPinReadStatus.NotFound);
        var challenge = await db.PickupChallenges.AsNoTracking()
            .SingleOrDefaultAsync(x => x.ChallengeId == challengeId, ct);
        if (challenge is null || challenge.TripId != tripId) return new(PickupPinReadStatus.NotFound);
        if (challenge.State == TripPickupChallenge.Revoked) return new(PickupPinReadStatus.Revoked);
        if (challenge.State == TripPickupChallenge.Expired) return new(PickupPinReadStatus.Expired);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        if (now >= challenge.ExpiresAt) return new(PickupPinReadStatus.Expired);
        try
        {
            return new(PickupPinReadStatus.Found, challenge.ChallengeId, protector.Unprotect(challenge.PinProtected),
                challenge.ExpiresAt, challenge.State);
        }
        catch (CryptographicException)
        {
            return new(PickupPinReadStatus.Unavailable);
        }
    }

    public async Task<PickupVerifyResult> VerifyAsync(Guid tripId, string driverId,
        Guid challengeId, string pin, DateTime nowUtc, CancellationToken ct = default)
    {
        if (tripId == Guid.Empty || string.IsNullOrWhiteSpace(driverId) || driverId.Length > 128 ||
            challengeId == Guid.Empty || string.IsNullOrWhiteSpace(pin) ||
            pin.Length != PickupChallengeFactory.PinDigits || !pin.All(char.IsAsciiDigit))
            return new(PickupVerifyStatus.Invalid);

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var trip = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (trip is null) return new(PickupVerifyStatus.NotFound);
            if (!string.Equals(trip.AssignedDriverId, driverId, StringComparison.Ordinal) ||
                trip.CurrentPickupChallengeId != challengeId || trip.ReservationId is not { } reservationId)
                return new(PickupVerifyStatus.StaleAssignment);

            var challenge = (await db.PickupChallenges.FromSqlInterpolated(
                $"SELECT * FROM trip_pickup_challenges WHERE challenge_id = {challengeId} FOR UPDATE").ToListAsync(ct))
                .SingleOrDefault();
            if (challenge is null || !challenge.IsCurrentAssignment(trip.TripId, trip.MatchingRound, reservationId, driverId))
                return new(PickupVerifyStatus.StaleAssignment);
            if (challenge.State == TripPickupChallenge.Revoked) return new(PickupVerifyStatus.Revoked);
            if (challenge.State == TripPickupChallenge.Expired) return new(PickupVerifyStatus.Expired);
            // Expiry is authoritative even for an already-verified row: Start
            // must never rely on a challenge past its server-owned lifetime.
            if (now >= challenge.ExpiresAt)
            {
                challenge.Expire(now);
                await db.SaveChangesAsync(ct);
                await tx.CommitAsync(ct);
                return new(PickupVerifyStatus.Expired, ChallengeId: challengeId);
            }
            // Same already-verified current challenge is canonical success.
            if (challenge.State == TripPickupChallenge.Verified)
                return new(PickupVerifyStatus.ReplayVerified, ChallengeId: challengeId);

            var offsetNow = new DateTimeOffset(now, TimeSpan.Zero);
            var attempts = new PickupPinAttemptState(challenge.FailedAttempts,
                ToOffset(challenge.WindowStartedAt), ToOffset(challenge.LockedUntil));
            var decision = Policy.Evaluate(attempts, offsetNow);
            if (!decision.Allowed)
                return new(PickupVerifyStatus.Locked, 0, decision.RetryAfter, challengeId);

            string expected;
            try { expected = protector.Unprotect(challenge.PinProtected); }
            catch (CryptographicException) { return new(PickupVerifyStatus.Unavailable, ChallengeId: challengeId); }

            if (!CryptographicOperations.FixedTimeEquals(
                    Encoding.UTF8.GetBytes(expected), Encoding.UTF8.GetBytes(pin)))
            {
                var failed = Policy.RecordFailure(attempts, offsetNow);
                challenge.RecordFailure(failed.FailedAttempts, failed.WindowStartedAt?.UtcDateTime,
                    failed.LockedUntil?.UtcDateTime, now);
                await db.SaveChangesAsync(ct);
                await tx.CommitAsync(ct);
                var after = Policy.Evaluate(failed, offsetNow);
                return after.Allowed
                    ? new(PickupVerifyStatus.InvalidPin, after.RemainingAttempts, null, challengeId)
                    : new(PickupVerifyStatus.Locked, 0, after.RetryAfter, challengeId);
            }

            challenge.MarkVerified(now);
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
            return new(PickupVerifyStatus.Verified, decision.RemainingAttempts, null, challengeId);
        }
        catch (Exception ex) when (ex is NpgsqlException { IsTransient: true } or TimeoutException or IOException)
        {
            return new(PickupVerifyStatus.Unavailable, ChallengeId: challengeId);
        }
    }

    public async Task<bool> IsCurrentVerifiedAsync(TripRecord trip, DateTime nowUtc, CancellationToken ct = default)
    {
        if (trip.CurrentPickupChallengeId is not { } challengeId || trip.AssignedDriverId is null ||
            trip.ReservationId is not { } reservationId) return false;
        await using var db = new TripDbContext(options);
        var challenge = await db.PickupChallenges.AsNoTracking()
            .SingleOrDefaultAsync(x => x.ChallengeId == challengeId, ct);
        if (challenge is null || challenge.State != TripPickupChallenge.Verified) return false;
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        return challenge.ExpiresAt > now &&
            challenge.IsCurrentAssignment(trip.TripId, trip.MatchingRound, reservationId, trip.AssignedDriverId);
    }

    public static async Task<(string State, DateTime? ExpiresAt)> GetStateAsync(
        TripDbContext db, Guid? challengeId, CancellationToken ct = default)
    {
        if (challengeId is not { } id) return ("NONE", null);
        var challenge = await db.PickupChallenges.AsNoTracking()
            .SingleOrDefaultAsync(x => x.ChallengeId == id, ct);
        return challenge is null ? ("NONE", null) : (challenge.State, challenge.ExpiresAt);
    }

    /// <summary>
    /// Revokes every ACTIVE/VERIFIED challenge for this Trip and clears the
    /// Trip pointer. The caller owns the transaction/SaveChanges; no network IO.
    /// </summary>
    public static void RevokeCurrent(TripDbContext db, Domain.Trip trip, DateTime nowUtc)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var current = db.PickupChallenges
            .Where(x => x.TripId == trip.TripId &&
                (x.State == TripPickupChallenge.Active || x.State == TripPickupChallenge.Verified))
            .ToList();
        foreach (var challenge in current) challenge.Revoke(now);
        trip.ClearPickupChallenge();
    }

    private static DateTimeOffset? ToOffset(DateTime? value) =>
        value is { } utc ? new DateTimeOffset(DateTime.SpecifyKind(utc, DateTimeKind.Utc), TimeSpan.Zero) : null;
}
