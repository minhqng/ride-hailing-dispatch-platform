namespace Driver.Application;

/// <summary>
/// Read-only reservation outcome lookup (application-level, no HTTP endpoint). Carries the
/// full (D,T,R) identity so answers never confuse historical with present-tense ownership.
/// </summary>
public sealed record QueryReservationOutcomeRequest(
    string DriverId,
    Guid TripId,
    Guid ReservationId);
