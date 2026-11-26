using Trip.Domain;

namespace Trip.Application;

// Deterministic P0 fare policy for CreateRide (IMPLEMENTATION DECISION).
//
// Canonical constraints (docs/00 §3.6, docs/01 §1.1): server-owned,
// deterministic/simple, no surge, frozen into Trip. The exact formula is NOT
// frozen by canonical docs, so this file freezes the implementation baseline:
//
//   policy  = "p0-v1" (MOTORBIKE), "p0-v1-car", "p0-v1-large-car"
//   currency = "VND" (matches existing TripSnapshot fixtures; not canonical)
//   inputs  = validated pickup + dropoff GeoPoints + service tier
//   distance = Haversine meters, earth radius 6_371_000 m
//   raw      = 15_000 + distanceKm * 12_000
//   priced   = raw * tier multiplier (1.0 / 1.5 / 2.0)
//   amount   = round(priced / 1000) * 1000, AwayFromZero, minor units (dong)
//
// Properties: same pickup/dropoff + same policy version -> same amount;
// zero distance -> base fare; no external map/route/ETA provider; no surge.
// Replay under the same idempotency key returns the stored FareSnapshot and
// never recomputes this policy.
public static class P0FarePolicy
{
    // MOTORBIKE keeps the original version/amount so existing clients and
    // persisted snapshots remain byte-compatible. CAR/LARGE_CAR are additive
    // deterministic multipliers with their own price versions.
    public const string PriceVersion = "p0-v1";

    public const string CarPriceVersion = "p0-v1-car";

    public const string LargeCarPriceVersion = "p0-v1-large-car";

    public const string Currency = "VND";

    public const long BaseFareMinor = 15_000;

    public const long PerKilometerMinor = 12_000;

    public const double EarthRadiusMeters = 6_371_000;

    public const double CarMultiplier = 1.5;

    public const double LargeCarMultiplier = 2.0;

    public static FareSnapshot Freeze(GeoPoint pickup, GeoPoint dropoff, DateTime nowUtc) =>
        Freeze(pickup, dropoff, nowUtc, TripServiceTier.Motorbike);

    public static FareSnapshot Freeze(
        GeoPoint pickup, GeoPoint dropoff, DateTime nowUtc, string serviceTier)
    {
        ArgumentNullException.ThrowIfNull(pickup);
        ArgumentNullException.ThrowIfNull(dropoff);
        if (!TripServiceTier.TryNormalize(serviceTier, out var tier))
        {
            throw new ArgumentException("Unknown service tier.", nameof(serviceTier));
        }

        var distanceMeters = HaversineMeters(
            pickup.Latitude, pickup.Longitude,
            dropoff.Latitude, dropoff.Longitude);

        var raw = BaseFareMinor + (distanceMeters / 1000.0) * PerKilometerMinor;
        var multiplier = tier switch
        {
            TripServiceTier.Car => CarMultiplier,
            TripServiceTier.LargeCar => LargeCarMultiplier,
            _ => 1.0,
        };
        var priced = raw * multiplier;
        var rounded = Math.Round(priced / 1000.0, MidpointRounding.AwayFromZero) * 1000;
        var amount = (long)rounded;

        var priceVersion = tier switch
        {
            TripServiceTier.Car => CarPriceVersion,
            TripServiceTier.LargeCar => LargeCarPriceVersion,
            _ => PriceVersion,
        };

        return new FareSnapshot(amount, Currency, priceVersion, nowUtc);
    }

    public static double HaversineMeters(double lat1, double lon1, double lat2, double lon2)
    {
        static double ToRad(double deg) => deg * Math.PI / 180.0;

        var dLat = ToRad(lat2 - lat1);
        var dLon = ToRad(lon2 - lon1);
        var a = Math.Sin(dLat / 2) * Math.Sin(dLat / 2) +
                Math.Cos(ToRad(lat1)) * Math.Cos(ToRad(lat2)) *
                Math.Sin(dLon / 2) * Math.Sin(dLon / 2);
        var c = 2 * Math.Asin(Math.Min(1.0, Math.Sqrt(a)));
        return EarthRadiusMeters * c;
    }
}
