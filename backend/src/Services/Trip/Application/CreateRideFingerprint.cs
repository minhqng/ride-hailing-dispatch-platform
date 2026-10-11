using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Trip.Application;

// Stable logical request identity for CreateRide idempotency.
//
// Distinguishes "same key + same logical request" (replay) from "same key +
// conflicting request" (conflict). The canonical logical input is the parsed
// pickup/dropoff coordinate pair only: server-generated tripId/timestamps,
// computed fare, HTTP formatting and JSON property order are NOT part of the
// fingerprint. If there is no client quote identity, the server FareSnapshot
// is not part of the client's logical request.
//
// Canonicalization: parsed double values formatted with G17 invariant (so
// 21, 21.0 and 21.000 compare equal), joined deterministically, then SHA-256
// hex (built-in cryptography, no new package). The hash is a logical-equality
// tool only, never a secret/credential/authorization token.
public static class CreateRideFingerprint
{
    public static string Compute(double pickupLat, double pickupLon, double dropoffLat, double dropoffLon)
    {
        var canonical = string.Join('|',
            pickupLat.ToString("G17", CultureInfo.InvariantCulture),
            pickupLon.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLat.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLon.ToString("G17", CultureInfo.InvariantCulture));

        var bytes = Encoding.UTF8.GetBytes(canonical);
        var hash = SHA256.HashData(bytes);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public static string CanonicalPreview(double pickupLat, double pickupLon, double dropoffLat, double dropoffLon) =>
        string.Join('|',
            pickupLat.ToString("G17", CultureInfo.InvariantCulture),
            pickupLon.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLat.ToString("G17", CultureInfo.InvariantCulture),
            dropoffLon.ToString("G17", CultureInfo.InvariantCulture));
}
