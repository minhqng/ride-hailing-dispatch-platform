using System.Text.Json;
using System.Text;
using Driver.Infrastructure.Persistence;
using RideHailing.Messaging;

namespace Driver.Messaging;

public static class DriverRelayEligibility
{
    public static IReadOnlySet<string> OwnedEvents { get; } = new HashSet<string>(StringComparer.Ordinal) { "DriverAvailable", "DriverOffline", "DriverReserved", "DriverReservationReleased", "DriverAccepted" };

    public static MessageEnvelopeV1<JsonElement>? Read(DriverOutboxRecord row, IReadOnlySet<string> approved)
    {
        try
        {
            if (!OwnedEvents.Contains(row.MessageType) || !approved.Contains(row.MessageType)) return null;
            using var json = JsonDocument.Parse(row.EnvelopeJson);
            if (!Unique(json.RootElement)) return null;
            var message = json.RootElement.Deserialize<MessageEnvelopeV1<JsonElement>>();
            if (message is null) return null;
            message.Validate();
            if (Encoding.UTF8.GetByteCount(message.CorrelationId) > byte.MaxValue) return null;
            // Reject unknown/missing envelope fields rather than silently dropping or inventing them.
            using var roundTrip = JsonDocument.Parse(JsonSerializer.Serialize(message));
            if (!JsonElement.DeepEquals(json.RootElement, roundTrip.RootElement) ||
                message.MessageId != row.MessageId || message.MessageType != row.MessageType ||
                message.Payload.ValueKind != JsonValueKind.Object ||
                message.OccurredAt.UtcTicks / 10 != row.OccurredAt.Ticks / 10) return null;
            var p = message.Payload;
            if (row.MessageType == "DriverAccepted" && (!p.TryGetProperty("operationId", out var operation) ||
                operation.ValueKind != JsonValueKind.String || !operation.TryGetGuid(out var operationId) || operationId == Guid.Empty)) return null;
            if (message.SchemaVersion != row.SchemaVersion || message.AggregateId != row.DriverId ||
                message.AggregateVersion != row.AggregateVersion || row.AggregateVersion < 1 ||
                message.CorrelationId != row.CorrelationId || message.CausationId != row.CausationId ||
                p.GetProperty("driverId").GetString() != row.DriverId ||
                ReadGuid(p.GetProperty("tripId")) != row.TripId ||
                ReadGuid(p.GetProperty("reservationId")) != row.ReservationId ||
                ReadInt(p.GetProperty("matchingRound")) != row.MatchingRound ||
                !p.TryGetProperty("releaseReason", out var reason) ||
                reason.ValueKind is not (JsonValueKind.Null or JsonValueKind.String)) return null;
            if (row.MessageType is "DriverReserved" or "DriverReservationReleased" or "DriverAccepted")
            {
                if (row.TripId is null || row.TripId == Guid.Empty || row.ReservationId is null ||
                    row.ReservationId == Guid.Empty || row.MatchingRound is null or < 0) return null;
            }
            else if (row.TripId is not null || row.ReservationId is not null || row.MatchingRound is not null) return null;
            return message;
        }
        catch (Exception ex) when (ex is JsonException or ArgumentException or InvalidOperationException or KeyNotFoundException or FormatException or OverflowException)
        { return null; }
    }

    private static bool Unique(JsonElement value) => value.ValueKind switch
    {
        JsonValueKind.Object => value.EnumerateObject().Select(p => p.Name).Distinct(StringComparer.Ordinal).Count() == value.EnumerateObject().Count() && value.EnumerateObject().All(p => Unique(p.Value)),
        JsonValueKind.Array => value.EnumerateArray().All(Unique),
        _ => true
    };
    private static Guid? ReadGuid(JsonElement p) => p.ValueKind == JsonValueKind.Null ? null : p.GetGuid();
    private static int? ReadInt(JsonElement p) => p.ValueKind == JsonValueKind.Null ? null : p.GetInt32();
}
