namespace Driver.Api;

/// <summary>
/// Service-to-service current device location projection consumed by Trip for
/// the Rider map. Read-only: values come from the authoritative Driver row,
/// never from the rebuildable Redis projection.
/// </summary>
public sealed record DriverLocationContract(
    string DriverId,
    double Latitude,
    double Longitude,
    DateTime CapturedAt,
    double? AccuracyMeters,
    string Status);
