namespace Driver.Application;

/// <summary>
/// W7 guarded ReleaseDriver command (B-W07-02). Releases exactly the
/// CURRENT reservation: <c>driverId + tripId + reservationId</c> fencing.
/// An optional bounded <c>ReleaseReason</c> is audit only (never a fence).
/// All identities arrive from the caller — the service never mints, invents
/// or defaults an identity. No matchingRound, no expectedVersion: trip plus
/// reservation identity is the ownership fence (docs/01 §6.7, §6.9).
/// </summary>
public sealed record ReleaseDriverRequest(
    string DriverId,
    Guid TripId,
    Guid ReservationId,
    string? ReleaseReason = null);
