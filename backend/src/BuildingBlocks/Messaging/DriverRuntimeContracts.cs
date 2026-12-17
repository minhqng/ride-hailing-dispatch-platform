using System.Text.Json.Serialization;

namespace RideHailing.Messaging;

// Trip-to-Driver wire contract. Service identity is authenticated by the host, never by these fields.
public sealed record DriverRuntimeCommand(Guid OperationId, Guid TripId, string DriverId,
    Guid ReservationId, int MatchingRound, int ExpectedVersion, string CorrelationId, int SchemaVersion = 1,
    // Release-only lineage. Null keeps every legacy command byte-compatible:
    // Driver treats an absent reason as "cancelled".
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    string? ReleaseReason = null);

public sealed record DriverAssignmentState(string DriverId, string Status, int Version,
    Guid? TripId, Guid? ReservationId, int? MatchingRound, long SessionEpoch, string? SessionId,
    // Driver-owned authoritative reservation start. Trip uses it only to
    // derive the server offer TTL/expiry; it never treats it as Trip state.
    DateTime? ReservedAt = null);

public sealed record DriverRuntimeResult(string Outcome, int? Version = null);

public sealed record DriverTripAuthorityQuery(string Operation, DriverRuntimeCommand Command);

public sealed record DriverTripAuthorityResult(bool Granted);
