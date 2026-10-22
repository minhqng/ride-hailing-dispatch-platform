namespace Driver.Infrastructure.Persistence;

public sealed class DriverOutboxRecord
{
    public Guid MessageId { get; init; }
    public string DriverId { get; init; } = "";
    public int AggregateVersion { get; init; }
    public string MessageType { get; init; } = "";
    public int SchemaVersion { get; init; } = 1;
    public string EnvelopeJson { get; init; } = "";
    public DateTime OccurredAt { get; init; }
    public string? CorrelationId { get; init; }
    public string? CausationId { get; init; }
    public Guid? TripId { get; init; }
    public Guid? ReservationId { get; init; }
    public int? MatchingRound { get; init; }
    public string DeliveryState { get; internal set; } = "PENDING";
    public int AttemptCount { get; internal set; }
    public DateTime? NextAttemptAt { get; internal set; }
    public string? WorkerId { get; internal set; }
    public Guid? LeaseToken { get; internal set; }
    public DateTime? LeaseExpiresAt { get; internal set; }
    public DateTime? ConfirmedAt { get; internal set; }
    public string? LastOutcome { get; internal set; }
    public string? LastErrorCode { get; internal set; }
}
