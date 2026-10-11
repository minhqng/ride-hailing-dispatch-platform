namespace Driver.Api;

/// <summary>
/// Live-map safe DTO (B-W04-M02). Projection only; marker ≠ assignment.
/// Rider renders assignment only from canonical Trip snapshot refetch.
/// </summary>
public sealed record LiveMapDriverContract(
    string DriverId,
    string DerivedStatus,
    double Lat,
    double Lon,
    bool IsFresh);
