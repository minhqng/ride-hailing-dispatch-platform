using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Trip.Domain;

namespace Trip.Application;

// Stable logical request identity for CreateRide idempotency.
//
// Distinguishes "same key + same logical request" (replay) from "same key +
// conflicting request" (conflict). The canonical logical input is the parsed
// pickup/dropoff coordinate pair plus any non-default commercial choice
// (serviceTier/paymentMethod) and an optional client quoteId: server-generated
// tripId/timestamps, computed fare, HTTP formatting and JSON property order are
// NOT part of the fingerprint. Omitted/default commercial fields append
// nothing, so old clients keep their exact pre-parity identity.
//
// Canonicalization: parsed double values formatted with G17 invariant (so
// 21, 21.0 and 21.000 compare equal), joined deterministically, then SHA-256
// hex (built-in cryptography, no new package). The hash is a logical-equality
// tool only, never a secret/credential/authorization token.
public static class CreateRideFingerprint
{
    public static string Compute(double pickupLat, double pickupLon, double dropoffLat, double dropoffLon,
        string serviceTier = Trip.Domain.TripServiceTier.Default,
        string paymentMethod = Trip.Domain.TripPaymentMethod.Default,
        Guid? quoteId = null,
        string? promoCode = null,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var canonical = CanonicalPreview(
            pickupLat, pickupLon, dropoffLat, dropoffLon, serviceTier, paymentMethod, quoteId,
            promoCode, stops);

        var bytes = Encoding.UTF8.GetBytes(canonical);
        var hash = SHA256.HashData(bytes);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public static string CanonicalPreview(double pickupLat, double pickupLon, double dropoffLat, double dropoffLon,
        string serviceTier = Trip.Domain.TripServiceTier.Default,
        string paymentMethod = Trip.Domain.TripPaymentMethod.Default,
        Guid? quoteId = null,
        string? promoCode = null,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var canonical = string.Join('|',
            pickupLat.ToString("G17", CultureInfo.InvariantCulture),
            pickupLon.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLat.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLon.ToString("G17", CultureInfo.InvariantCulture));

        // Stops are part of the logical ride identity: same key with a
        // different ordered stop list must conflict, not replay. No stops
        // appends nothing so legacy fingerprints stay byte-identical.
        if (stops is { Count: > 0 })
        {
            foreach (var stop in stops)
            {
                canonical += "|stop:" +
                    stop.Latitude.ToString("G17", CultureInfo.InvariantCulture) + "," +
                    stop.Longitude.ToString("G17", CultureInfo.InvariantCulture);
            }
        }

        // Only non-default commercial inputs extend the identity, so an old
        // client's same-key retry keeps replaying across the upgrade.
        if (!string.Equals(serviceTier, Trip.Domain.TripServiceTier.Default, StringComparison.Ordinal))
        {
            canonical += "|tier:" + serviceTier;
        }

        if (!string.Equals(paymentMethod, Trip.Domain.TripPaymentMethod.Default, StringComparison.Ordinal))
        {
            canonical += "|pay:" + paymentMethod;
        }

        if (quoteId is { } id)
        {
            canonical += "|quote:" + id.ToString("D");
        }

        if (!string.IsNullOrWhiteSpace(promoCode))
        {
            canonical += "|promo:" + promoCode.Trim().ToUpperInvariant();
        }

        return canonical;
    }
}
