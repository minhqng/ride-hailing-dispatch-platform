namespace Driver.Api;

/// <summary>
/// Live-map safe DTO. Projection only: a marker is not an assignment; Rider renders
/// the assignment only from the canonical Trip snapshot.
/// </summary>
public sealed record LiveMapDriverContract(
    string DriverId,
    string DerivedStatus,
    double Lat,
    double Lon,
    bool IsFresh);
