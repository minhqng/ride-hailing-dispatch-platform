namespace Trip.Domain;

// Ordered intermediate stops for one ride. At most two are permitted; the route
// is always pickup -> stops (in request order) -> dropoff. Stops are
// coordinates only: names/place ids/geocoding belong to a later contract.
public static class TripStops
{
    public const int MaxStops = 2;

    // Same tolerance QuoteLockPolicy uses for pickup/dropoff equality. A stop
    // equal to its adjacent point would make Valhalla's leg meaningless and is
    // rejected before routing/pricing.
    public const double CoordinateTolerance = 1e-9;

    // Validates the ordered stop list against the fixed route endpoints and
    // returns an immutable snapshot. Null/empty means "no stops".
    public static IReadOnlyList<GeoPoint> Validate(
        IReadOnlyList<GeoPoint>? stops, GeoPoint pickup, GeoPoint dropoff)
    {
        ArgumentNullException.ThrowIfNull(pickup);
        ArgumentNullException.ThrowIfNull(dropoff);

        if (stops is null || stops.Count == 0)
        {
            return Array.Empty<GeoPoint>();
        }

        if (stops.Count > MaxStops)
        {
            throw new ArgumentException(
                $"At most {MaxStops} intermediate stops are allowed.", nameof(stops));
        }

        var points = new GeoPoint[stops.Count];
        var previous = pickup;
        for (var i = 0; i < stops.Count; i++)
        {
            var stop = stops[i]
                ?? throw new ArgumentException("A stop must be a latitude/longitude point.", nameof(stops));

            if (SamePoint(previous, stop))
            {
                throw new ArgumentException(
                    "A stop must differ from the adjacent pickup, stop or dropoff.", nameof(stops));
            }

            points[i] = stop;
            previous = stop;
        }

        if (SamePoint(previous, dropoff))
        {
            throw new ArgumentException(
                "A stop must differ from the adjacent pickup, stop or dropoff.", nameof(stops));
        }

        return Array.AsReadOnly(points);
    }

    public static bool SamePoint(GeoPoint left, GeoPoint right) =>
        Math.Abs(left.Latitude - right.Latitude) <= CoordinateTolerance &&
        Math.Abs(left.Longitude - right.Longitude) <= CoordinateTolerance;

    // Ordered, tolerance-based equality used by quote redemption. A quote
    // without stops is only redeemable by a request without stops.
    public static bool SequenceEqual(
        IReadOnlyList<GeoPoint>? left, IReadOnlyList<GeoPoint>? right)
    {
        var leftCount = left?.Count ?? 0;
        var rightCount = right?.Count ?? 0;
        if (leftCount != rightCount)
        {
            return false;
        }

        for (var i = 0; i < leftCount; i++)
        {
            if (!SamePoint(left![i], right![i]))
            {
                return false;
            }
        }

        return true;
    }
}
