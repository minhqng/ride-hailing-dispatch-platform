namespace Driver.Api;

/// <summary>
/// Driver state shape. No authority: canonical state is served by Driver Service
/// and Android only renders it.
/// </summary>
public sealed record DriverStateContract(
    string DriverId,
    string Status,
    int Version,
    string? CurrentTripId,
    string? CurrentReservationId,
    long SessionEpoch = 0);
