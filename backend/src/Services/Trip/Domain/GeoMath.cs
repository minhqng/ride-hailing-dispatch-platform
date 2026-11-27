namespace Trip.Domain;

// Neutral geodesic helpers shared by the pricing route fallback and the
// legacy P0 fare policy. This is intentionally NOT a routing provider: it is
// the straight-line emergency distance used only when routing is allowed to
// fail open (Development or an explicit configuration override).
public static class GeoMath
{
    public const double EarthRadiusMeters = 6_371_000;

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
