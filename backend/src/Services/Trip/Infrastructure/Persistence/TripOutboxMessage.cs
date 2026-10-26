using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using RideHailing.Messaging;

namespace Trip.Infrastructure.Persistence;

public sealed class TripOutboxMessage
{
    public Guid MessageId { get; set; }
    public string AggregateType { get; set; } = "Trip";
    public Guid AggregateId { get; set; }
    public long AggregateVersion { get; set; }
    public string MessageType { get; set; } = "";
    public int SchemaVersion { get; set; } = 1;
    public string Payload { get; set; } = "{}";
    public string Headers { get; set; } = "{}";
    public DateTime OccurredAt { get; set; }
    public string Status { get; set; } = "PENDING";
    public int AttemptCount { get; set; }
    public DateTime NextAttemptAt { get; set; }
    public DateTime? PublishedAt { get; set; }
    public string? LastError { get; set; }
    public string Exchange { get; set; } = RabbitTopologyV1.CommandsExchange;
    public string RoutingKey { get; set; } = "";
    public string CorrelationId { get; set; } = "";
    public string? CausationId { get; set; }

    public static Guid Identity(Guid tripId, string intent) => new(SHA256.HashData(
        Encoding.UTF8.GetBytes($"trip/v1/{tripId:D}/{intent}"))[..16]);

    public static TripOutboxMessage Create(Guid tripId, long version, string type, string identity,
        string routingKey, object payload, DateTime now, string? correlationId = null, string? causationId = null) => new()
    {
        MessageId = Identity(tripId, identity), AggregateId = tripId, AggregateVersion = version,
        MessageType = type, Payload = JsonSerializer.Serialize(payload, new JsonSerializerOptions(JsonSerializerDefaults.Web)),
        Headers = JsonSerializer.Serialize(TraceContextHeaders.Capture()),
        OccurredAt = now, NextAttemptAt = now, RoutingKey = routingKey,
        CorrelationId = correlationId ?? tripId.ToString("D"), CausationId = causationId
    };
}
