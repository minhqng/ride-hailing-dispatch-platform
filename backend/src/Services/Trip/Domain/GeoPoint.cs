namespace Trip.Domain;

// Immutable server-side geographic point (docs/02 §8.2).
//
// Geometric validity only: finite coordinates inside the WGS-84 ranges.
// Validity is NOT routability — no geocoding, routing, ETA or map services.
public sealed record GeoPoint
{
    public double Latitude { get; init; }

    public double Longitude { get; init; }

    public GeoPoint(double latitude, double longitude)
    {
        if (!double.IsFinite(latitude) || latitude is < -90 or > 90)
        {
            throw new ArgumentOutOfRangeException(
                nameof(latitude), latitude, "Latitude must be finite and within [-90, 90].");
        }

        if (!double.IsFinite(longitude) || longitude is < -180 or > 180)
        {
            throw new ArgumentOutOfRangeException(
                nameof(longitude), longitude, "Longitude must be finite and within [-180, 180].");
        }

        Latitude = latitude;
        Longitude = longitude;
    }
}
