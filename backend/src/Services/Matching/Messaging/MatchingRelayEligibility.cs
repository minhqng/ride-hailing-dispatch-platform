using System.Text.Json;
using System.Text;
using Matching.Infrastructure.Persistence;
using RideHailing.Messaging;

namespace Matching.Messaging;

public static class MatchingRelayEligibility
{
    public const string Failed = "MatchingFailed";
    public const string Progressed = "MatchingProgressed";

    public static IReadOnlySet<string> OwnedEvents { get; } =
        new HashSet<string>(StringComparer.Ordinal) { Failed, Progressed };

    public static string? RoutingKey(string messageType) => messageType switch
    {
        Failed => "matching.failed",
        Progressed => "matching.progressed",
        _ => null
    };

    public static MessageEnvelopeV1<JsonElement>? Read(MatchingOutboxRecord row, IReadOnlySet<string> approved)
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
                message.OccurredAt.UtcTicks / 10 != row.CreatedAt.Ticks / 10) return null;
            var p = message.Payload;
            if (row.TripId == Guid.Empty || row.MatchingRound < 0 ||
                message.AggregateId != row.TripId.ToString("D") || message.AggregateVersion is null or < 1 ||
                p.GetProperty("TripId").GetGuid() != row.TripId ||
                p.GetProperty("MatchingRound").GetInt32() != row.MatchingRound ||
                p.GetProperty("WorkflowVersion").GetInt64() != message.AggregateVersion) return null;

            if (row.MessageType == Failed)
                return p.GetProperty("ResultIdentity").GetGuid() == message.MessageId ? message : null;

            var stage = p.GetProperty("Stage").GetString();
            var status = p.GetProperty("Status").GetString();
            return stage is "S0" or "S1" or "S2" &&
                status is "OPEN" or "EXHAUSTED" or "UNKNOWN" or "RESERVED" ? message : null;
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
}
