using Trip.Domain;

namespace Trip.Application;

// Read-only P0 fare quote over the SAME deterministic fare policy used by
// CreateRide (P0FarePolicy, price version "p0-v1"). IMPLEMENTATION DECISION:
//
//   quote version = "quote-v1"
//   ttl           = 5 minutes
//   distance      = Haversine straight-line km (no routing provider)
//   eta           = ceil(distanceKm / 25 km/h), minimum 1 minute
//
// A quote is NOT authority and is never persisted. quoteId is an opaque
// correlation value for the caller only; CreateRide ignores it, recomputes
// the fare from its own validated pickup/dropoff and freezes a fresh
// FareSnapshot. Repeating a quote request is therefore safe and may return a
// new quoteId; only CreateRide is idempotent.
//
// ETA is a deterministic P0 estimate, not a routing promise. No map, traffic,
// surge or promo input exists in this policy. Optional tier/payment context
// extends the additive commercial contract without changing the response shape
// or making the quote authoritative.
public sealed record RideQuote(
    Guid QuoteId,
    FareSnapshot Fare,
    double DistanceKm,
    int EtaMinutes,
    DateTime ExpiresAt,
    string QuoteVersion)
{
    // Additive commercial context. Defaults keep the original advisory quote
    // contract for clients that omit these fields entirely.
    public string ServiceTier { get; init; } = TripServiceTier.Default;

    public string PaymentMethod { get; init; } = TripPaymentMethod.Default;
}

public static class RideQuotePolicy
{
    public const string QuoteVersion = "quote-v1";

    public static readonly TimeSpan Ttl = TimeSpan.FromMinutes(5);

    // Straight-line urban baseline for the P0 estimate only. Not canonical.
    public const double AssumedAverageSpeedKmPerHour = 25.0;

    public const int MinimumEtaMinutes = 1;

    public static bool TryCreate(
        double? pickupLatitude,
        double? pickupLongitude,
        double? dropoffLatitude,
        double? dropoffLongitude,
        DateTime nowUtc,
        out RideQuote quote,
        out string? validationError) =>
        TryCreate(pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude,
            nowUtc, null, null, out quote, out validationError);

    public static bool TryCreate(
        double? pickupLatitude,
        double? pickupLongitude,
        double? dropoffLatitude,
        double? dropoffLongitude,
        DateTime nowUtc,
        string? serviceTier,
        string? paymentMethod,
        out RideQuote quote,
        out string? validationError)
    {
        quote = null!;
        validationError = null;

        if (!TripServiceTier.TryNormalize(serviceTier, out var tier))
        {
            validationError = "Unknown service tier.";
            return false;
        }

        if (!TripPaymentMethod.TryNormalize(paymentMethod, out var payment))
        {
            validationError = "Unknown payment method.";
            return false;
        }

        if (pickupLatitude is null || pickupLongitude is null ||
            dropoffLatitude is null || dropoffLongitude is null)
        {
            validationError = "Pickup and dropoff latitude/longitude are required.";
            return false;
        }

        var coordinates = new[]
        {
            pickupLatitude.Value, pickupLongitude.Value,
            dropoffLatitude.Value, dropoffLongitude.Value
        };
        if (coordinates.Any(value => !double.IsFinite(value)))
        {
            validationError = "Coordinates must be finite.";
            return false;
        }

        GeoPoint pickup;
        GeoPoint dropoff;
        try
        {
            pickup = new GeoPoint(pickupLatitude.Value, pickupLongitude.Value);
            dropoff = new GeoPoint(dropoffLatitude.Value, dropoffLongitude.Value);
        }
        catch (Exception ex) when (ex is ArgumentOutOfRangeException or ArgumentException)
        {
            validationError = ex.Message;
            return false;
        }

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var distanceMeters = P0FarePolicy.HaversineMeters(
            pickup.Latitude, pickup.Longitude,
            dropoff.Latitude, dropoff.Longitude);
        var distanceKm = distanceMeters / 1000.0;

        // Same fare policy/version as CreateRide: the quote previews exactly
        // what CreateRide will freeze when called with the same points and a
        // moment later (the amount does not depend on time).
        var fare = P0FarePolicy.Freeze(pickup, dropoff, now, tier);

        var etaMinutes = (int)Math.Ceiling(
            distanceKm / AssumedAverageSpeedKmPerHour * 60.0);
        if (etaMinutes < MinimumEtaMinutes)
        {
            etaMinutes = MinimumEtaMinutes;
        }

        quote = new RideQuote(
            Guid.NewGuid(),
            fare,
            distanceKm,
            etaMinutes,
            now.Add(Ttl),
            QuoteVersion)
        {
            ServiceTier = tier,
            PaymentMethod = payment,
        };
        return true;
    }
}
