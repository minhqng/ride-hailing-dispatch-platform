namespace Driver.Application;

/// <summary>
/// W7 read-only reservation outcome lookup (Slice-1 Driver read path,
/// prerequisite for later reconciliation). Application-level query service
/// only — no HTTP endpoint in Slice 1. Carries the full (D,T,R) identity so
/// answers can never confuse historical ownership with present-tense
/// ownership.
/// </summary>
public sealed record QueryReservationOutcomeRequest(
    string DriverId,
    Guid TripId,
    Guid ReservationId);
