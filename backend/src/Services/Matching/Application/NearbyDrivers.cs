using System.Globalization;

namespace Matching.Application;

/// <summary>
/// Validated Rider query for the nearby-driver read model. Values are already
/// clamped by <see cref="NearbyDriversPolicy.TryCreate"/>; no request can widen
/// the server-side privacy bounds.
/// </summary>
public sealed record NearbyDriverQuery(
    double Latitude,
    double Longitude,
    double RadiusMeters,
    int MaxResults);

/// <summary>
/// Nearby read-model server policy (docs/MATCHING-REALTIME.md).
///
/// This endpoint is a PRIVACY-LIMITED projection, not a location feed:
/// exact driver positions are consumed server-side only to aggregate into a
/// fixed 250 m grid. Cells with fewer than three eligible drivers are omitted
/// (k-anonymity), and the response carries only coarse cell centres plus
/// anonymous count buckets. Driver ids, plates, reservation ids and raw
/// coordinates never cross the API boundary.
/// </summary>
public static class NearbyDriversPolicy
{
    public const double MinRadiusMeters = 200;
    public const double MaxRadiusMeters = 5000;
    public const double DefaultRadiusMeters = 1000;
    public const int DefaultMaxResults = 8;
    public const int MaxResultsLimit = 20;

    /// <summary>Bounded closest-first GEO scan; never unbounded.</summary>
    public const int MaxScan = 200;

    /// <summary>Fixed grid edge used only for aggregation, never returned raw.</summary>
    public const double CellSizeMeters = 250;

    /// <summary>Cells below this count are suppressed to prevent singling out.</summary>
    public const int MinimumDriversPerCell = 3;

    public static readonly TimeSpan FreshnessThreshold = TimeSpan.FromSeconds(60);

    public const string ProjectionVersion = "coarse-cells-v1";

    /// <summary>
    /// Parses and validates request query values. Invalid coordinates and
    /// non-numeric values are rejected (400); numeric radius/results outside
    /// the privacy bounds are clamped, never widened.
    /// </summary>
    public static bool TryCreate(
        string? latRaw,
        string? lonRaw,
        string? radiusMetersRaw,
        string? maxResultsRaw,
        out NearbyDriverQuery query,
        out string error)
    {
        query = new NearbyDriverQuery(0, 0, DefaultRadiusMeters, DefaultMaxResults);
        error = string.Empty;

        if (string.IsNullOrWhiteSpace(latRaw) || string.IsNullOrWhiteSpace(lonRaw))
        {
            error = "lat and lon are required.";
            return false;
        }

        if (!TryFiniteDouble(latRaw, out var latitude) || latitude is < -90 or > 90)
        {
            error = "lat must be a finite number in [-90, 90].";
            return false;
        }

        if (!TryFiniteDouble(lonRaw, out var longitude) || longitude is < -180 or > 180)
        {
            error = "lon must be a finite number in [-180, 180].";
            return false;
        }

        var radiusMeters = DefaultRadiusMeters;
        if (!string.IsNullOrWhiteSpace(radiusMetersRaw))
        {
            if (!TryFiniteDouble(radiusMetersRaw, out radiusMeters) || radiusMeters <= 0)
            {
                error = "radiusMeters must be a positive number.";
                return false;
            }

            radiusMeters = Math.Clamp(radiusMeters, MinRadiusMeters, MaxRadiusMeters);
        }

        var maxResults = DefaultMaxResults;
        if (!string.IsNullOrWhiteSpace(maxResultsRaw))
        {
            if (!int.TryParse(maxResultsRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out maxResults))
            {
                error = "maxResults must be an integer.";
                return false;
            }

            maxResults = Math.Clamp(maxResults, 1, MaxResultsLimit);
        }

        query = new NearbyDriverQuery(latitude, longitude, radiusMeters, maxResults);
        return true;
    }

    private static bool TryFiniteDouble(string raw, out double value) =>
        double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out value) &&
        double.IsFinite(value);
}

/// <summary>
/// Internal discovery evidence. <see cref="DriverId"/> is used only to join the
/// Redis GEO member with its projection metadata and is never serialized.
/// </summary>
public sealed record NearbyDriverPoint(
    string DriverId,
    double Latitude,
    double Longitude,
    double DistanceMeters);

public abstract record NearbyDiscoveryResult
{
    public sealed record Found(
        IReadOnlyList<NearbyDriverPoint> Drivers,
        bool Truncated) : NearbyDiscoveryResult;

    public sealed record DependencyUnavailable(string Reason) : NearbyDiscoveryResult;
}

/// <summary>
/// Read-only seam over the derived Redis GEO projection. A failure is
/// infrastructure uncertainty, never an empty nearby world.
/// </summary>
public interface INearbyDriverSource
{
    Task<NearbyDiscoveryResult> FindAsync(
        NearbyDriverQuery query,
        DateTime evaluatedAtUtc,
        CancellationToken ct = default);
}

/// <summary>One anonymous grid cell. The coordinates are the cell centroid.</summary>
public sealed record NearbyCellProjection(
    string CellId,
    double Latitude,
    double Longitude,
    int Count,
    string DistanceBucket);

/// <summary>
/// Privacy-limited nearby response. No stable driver identity is present.
/// </summary>
public sealed record NearbyDriversResponse(
    string AsOf,
    double RadiusMeters,
    double QuantizationMeters,
    int MinimumCellCount,
    string CountBucket,
    IReadOnlyList<NearbyCellProjection> Cells,
    bool Truncated,
    bool HintOnly,
    string Projection);

/// <summary>
/// Pure aggregation from internal points to the privacy-limited response.
/// Exact points exist only in memory for the duration of one request.
/// </summary>
public static class NearbyDriversProjection
{
    private const double MetersPerDegreeLatitude = 111_320d;

    public static NearbyDriversResponse Project(
        IEnumerable<NearbyDriverPoint> drivers,
        NearbyDriverQuery query,
        DateTime asOfUtc,
        bool scanTruncated = false)
    {
        ArgumentNullException.ThrowIfNull(drivers);

        var eligible = drivers
            .Where(p => IsInsideQuery(p, query))
            .ToList();

        var cellLatitude = NearbyDriversPolicy.CellSizeMeters / MetersPerDegreeLatitude;
        var longitudeScale = Math.Max(
            1d,
            MetersPerDegreeLatitude * Math.Cos(query.Latitude * Math.PI / 180d));
        var cellLongitude = NearbyDriversPolicy.CellSizeMeters / longitudeScale;

        var aggregated = eligible
            .GroupBy(p => CellIndex(p.Latitude, p.Longitude, cellLatitude, cellLongitude))
            .Select(group => BuildCell(group.Key, group.Count(), cellLatitude, cellLongitude, query))
            .Where(cell => cell.Count >= NearbyDriversPolicy.MinimumDriversPerCell)
            .OrderBy(cell => cell.DistanceFromQueryMeters)
            .ThenBy(cell => cell.Cell.CellId, StringComparer.Ordinal)
            .ToList();

        var truncated = scanTruncated || aggregated.Count > query.MaxResults;
        var cells = aggregated
            .Take(query.MaxResults)
            .Select(cell => cell.Cell)
            .ToList();

        return new NearbyDriversResponse(
            asOfUtc.ToUniversalTime().ToString("o", CultureInfo.InvariantCulture),
            query.RadiusMeters,
            NearbyDriversPolicy.CellSizeMeters,
            NearbyDriversPolicy.MinimumDriversPerCell,
            CountBucket(eligible.Count),
            cells,
            truncated,
            HintOnly: true,
            NearbyDriversPolicy.ProjectionVersion);
    }

    private static bool IsInsideQuery(NearbyDriverPoint point, NearbyDriverQuery query) =>
        double.IsFinite(point.Latitude) &&
        double.IsFinite(point.Longitude) &&
        point.Latitude is >= -90 and <= 90 &&
        point.Longitude is >= -180 and <= 180 &&
        DistanceMeters(query.Latitude, query.Longitude, point.Latitude, point.Longitude)
            <= query.RadiusMeters + 0.001;

    private static (long Latitude, long Longitude) CellIndex(
        double latitude,
        double longitude,
        double cellLatitude,
        double cellLongitude) =>
        ((long)Math.Floor(latitude / cellLatitude),
         (long)Math.Floor(longitude / cellLongitude));

    private static AggregatedCell BuildCell(
        (long Latitude, long Longitude) index,
        int count,
        double cellLatitude,
        double cellLongitude,
        NearbyDriverQuery query)
    {
        var centerLatitude = Nearest((index.Latitude + 0.5d) * cellLatitude);
        var centerLongitude = NormalizeLongitude(Nearest((index.Longitude + 0.5d) * cellLongitude));
        var distance = DistanceMeters(query.Latitude, query.Longitude, centerLatitude, centerLongitude);

        return new AggregatedCell(
            new NearbyCellProjection(
                string.Create(CultureInfo.InvariantCulture,
                    $"c{index.Latitude}_{index.Longitude}"),
                centerLatitude,
                centerLongitude,
                count,
                DistanceBucket(distance)),
            distance);
    }

    private static double Nearest(double value) =>
        Math.Round(value, 5, MidpointRounding.AwayFromZero);

    private static double NormalizeLongitude(double longitude)
    {
        while (longitude > 180d) longitude -= 360d;
        while (longitude < -180d) longitude += 360d;
        return longitude;
    }

    private static string CountBucket(int count) => count switch
    {
        <= 0 => "0",
        < NearbyDriversPolicy.MinimumDriversPerCell => "fewer-than-3",
        <= 5 => "3-5",
        <= 10 => "6-10",
        <= 20 => "11-20",
        <= 50 => "21-50",
        _ => "51+",
    };

    private static string DistanceBucket(double meters) => meters switch
    {
        < 250 => "0-250m",
        < 500 => "250-500m",
        < 1000 => "500-1000m",
        < 2000 => "1000-2000m",
        < 5000 => "2000-5000m",
        _ => "5000m+",
    };

    private static double DistanceMeters(double lat1, double lon1, double lat2, double lon2)
    {
        const double earthRadiusMeters = 6_371_000d;
        var dLat = (lat2 - lat1) * Math.PI / 180d;
        var dLon = (lon2 - lon1) * Math.PI / 180d;
        var a = Math.Sin(dLat / 2) * Math.Sin(dLat / 2) +
                Math.Cos(lat1 * Math.PI / 180d) * Math.Cos(lat2 * Math.PI / 180d) *
                Math.Sin(dLon / 2) * Math.Sin(dLon / 2);
        return 2 * earthRadiusMeters * Math.Asin(Math.Min(1d, Math.Sqrt(a)));
    }

    private sealed record AggregatedCell(NearbyCellProjection Cell, double DistanceFromQueryMeters)
    {
        public int Count => Cell.Count;
    }
}
