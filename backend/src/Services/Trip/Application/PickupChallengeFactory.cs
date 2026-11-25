using System.Globalization;
using System.Security.Cryptography;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

/// <summary>
/// Creates the one current pickup challenge for a just-recorded assignment.
/// PIN generation is server-side; tests may supply a deterministic PIN.
/// </summary>
public static class PickupChallengeFactory
{
    public const int PinDigits = 6;
    public static readonly TimeSpan Lifetime = TimeSpan.FromMinutes(30);

    public static TripPickupChallenge Create(Domain.Trip trip, DateTime nowUtc,
        PickupPinProtector protector, string? pin = null)
    {
        ArgumentNullException.ThrowIfNull(trip);
        ArgumentNullException.ThrowIfNull(protector);
        if (trip.AssignedDriverId is not { } driverId || trip.ReservationId is not { } reservationId)
            throw new InvalidOperationException("Pickup challenge requires a current assignment.");

        var pinValue = pin ?? RandomNumberGenerator.GetInt32(0, 1_000_000)
            .ToString("D6", CultureInfo.InvariantCulture);
        if (pinValue.Length != PinDigits || !pinValue.All(char.IsAsciiDigit))
            throw new ArgumentException($"Pickup PIN must be {PinDigits} digits.", nameof(pin));

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        return TripPickupChallenge.Create(
            Guid.NewGuid(), trip.TripId, trip.MatchingRound, reservationId, driverId,
            protector.Protect(pinValue), now.Add(Lifetime), now);
    }
}
