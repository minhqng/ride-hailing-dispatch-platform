namespace Driver.Api;

/// <summary>
/// Fixture contract for D (B-W03-M01). Shape only, no authority.
/// Canonical state is served by Driver Service; Android renders only.
/// </summary>
public sealed record DriverStateContract(
    string DriverId,
    string Status,
    int Version,
    string? CurrentTripId,
    string? CurrentReservationId,
    long SessionEpoch = 0);
