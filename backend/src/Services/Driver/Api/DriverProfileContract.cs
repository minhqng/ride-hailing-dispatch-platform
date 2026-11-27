namespace Driver.Api;

/// <summary>
/// Read-only Rider-visible Driver profile. Every personal/vehicle field is
/// nullable because the authority never invents values the Driver has not
/// configured.
/// </summary>
public sealed record DriverProfileContract(
    string DriverId,
    string? DisplayName,
    string? VehicleModel,
    string? VehicleColor,
    string? VehiclePlate,
    string Status);
