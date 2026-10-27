using System.Text.Json.Serialization;

namespace Driver.Messaging;

/// <summary>B-owned v1 local intents. Wire schema/routing require joint approval before publication.</summary>
public static class DriverTransitionEvents
{
    public const string TripStarted = "DriverTripStarted";
    public const string TripCompleted = "DriverTripCompleted";
    public const string Available = "DriverAvailable";
    public const string Offline = "DriverOffline";
    public const string Reserved = "DriverReserved";
    public const string ReservationReleased = "DriverReservationReleased";
}

/// <summary>Original source context, never reconstructed from a read model.</summary>
public sealed record DriverEventLineage(int? MatchingRound = null, string? CorrelationId = null,
    string? CausationId = null);

public sealed record DriverTransitionPayload(
    [property: JsonPropertyName("driverId")] string DriverId,
    [property: JsonPropertyName("tripId")] Guid? TripId = null,
    [property: JsonPropertyName("reservationId")] Guid? ReservationId = null,
    [property: JsonPropertyName("matchingRound")] int? MatchingRound = null,
    [property: JsonPropertyName("releaseReason")] string? ReleaseReason = null,
    [property: JsonPropertyName("operationId"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] Guid? OperationId = null);
