using System.Text.Json.Serialization;

namespace RideHailing.Messaging;

/// <summary>
/// Versioned integration metadata. Trace context belongs in transport headers;
/// this envelope carries business lineage and contains no secret payload fields.
/// </summary>
public sealed record MessageEnvelopeV1<TPayload>(
    [property: JsonPropertyName("messageId")] Guid MessageId,
    [property: JsonPropertyName("messageType")] string MessageType,
    [property: JsonPropertyName("schemaVersion")] int SchemaVersion,
    [property: JsonPropertyName("occurredAt")] DateTimeOffset OccurredAt,
    [property: JsonPropertyName("correlationId")] string CorrelationId,
    [property: JsonPropertyName("causationId")] string? CausationId,
    [property: JsonPropertyName("aggregateId")] string AggregateId,
    [property: JsonPropertyName("aggregateVersion")] long? AggregateVersion,
    [property: JsonPropertyName("payload")] TPayload Payload)
{
    public const int CurrentSchemaVersion = 1;

    public void Validate()
    {
        if (OccurredAt == default)
            throw new ArgumentException("occurredAt is required.", nameof(OccurredAt));
        if (MessageId == Guid.Empty)
            throw new ArgumentException("messageId must be a non-empty UUID.", nameof(MessageId));
        if (string.IsNullOrWhiteSpace(MessageType))
            throw new ArgumentException("messageType is required.", nameof(MessageType));
        if (SchemaVersion != CurrentSchemaVersion)
            throw new ArgumentOutOfRangeException(nameof(SchemaVersion), "Unsupported envelope schema version.");
        if (string.IsNullOrWhiteSpace(CorrelationId))
            throw new ArgumentException("correlationId is required.", nameof(CorrelationId));
        if (string.IsNullOrWhiteSpace(AggregateId))
            throw new ArgumentException("aggregateId is required.", nameof(AggregateId));
        if (AggregateVersion is < 0)
            throw new ArgumentOutOfRangeException(nameof(AggregateVersion));
        if (Payload is null)
            throw new ArgumentNullException(nameof(Payload));
    }
}
