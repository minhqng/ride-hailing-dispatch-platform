namespace RideHailing.Messaging;

// Narrow A/B wire. Service identity is authenticated by the host, never by these fields.
public sealed record DriverRuntimeCommand(Guid OperationId, Guid TripId, string DriverId,
    Guid ReservationId, int MatchingRound, int ExpectedVersion, string CorrelationId, int SchemaVersion = 1);

public sealed record DriverAssignmentState(string DriverId, string Status, int Version,
    Guid? TripId, Guid? ReservationId, int? MatchingRound, long SessionEpoch, string? SessionId);

public sealed record DriverRuntimeResult(string Outcome, int? Version = null);

public sealed record DriverTripAuthorityQuery(string Operation, DriverRuntimeCommand Command);

public sealed record DriverTripAuthorityResult(bool Granted);
