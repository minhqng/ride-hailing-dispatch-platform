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

/// <summary>
/// Authenticated Driver's own profile from driver_db. Rating aggregates are
/// Trip-owned (trip_ratings) and therefore not available here: null means
/// "not present in this authority", never a manufactured 0.
/// </summary>
public sealed record DriverSelfProfileContract(
    string DriverId,
    string? DisplayName,
    string? VehicleModel,
    string? VehicleColor,
    string? VehiclePlate,
    double? RatingAverage,
    int? RatingCount);
