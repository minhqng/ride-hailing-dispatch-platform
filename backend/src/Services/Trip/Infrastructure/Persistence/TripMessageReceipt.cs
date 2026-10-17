namespace Trip.Infrastructure.Persistence;

public sealed class TripMessageReceipt
{
    public Guid MessageId { get; set; }
    public Guid TripId { get; set; }
    public string SourceAggregateId { get; set; } = "";
    public long? SourceVersion { get; set; }
    public string Fingerprint { get; set; } = "";
    public string MessageType { get; set; } = "";
    public string Payload { get; set; } = "";
    public string CorrelationId { get; set; } = "";
    public string? CausationId { get; set; }
    public string Outcome { get; set; } = "";
    public DateTime CommittedAt { get; set; }
}
