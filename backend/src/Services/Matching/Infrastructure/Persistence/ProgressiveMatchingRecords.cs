namespace Matching.Infrastructure.Persistence;

public sealed class MatchingInputRecord
{
    public Guid TripId { get; init; }
    public int MatchingRound { get; init; }
    public double PickupLatitude { get; init; }
    public double PickupLongitude { get; init; }
    public long SourceVersion { get; init; }
    public Guid MessageId { get; init; }
    public string CorrelationId { get; init; } = "";
    public string CausationId { get; init; } = "";
    public string BusinessFingerprint { get; init; } = "";
    public string? RescueAdmissionJson { get; init; }
    public string PolicyJson { get; init; } = "";
    public DateTime AcceptedAt { get; init; }
}

/// <summary>
/// Trip-authored cancellation evidence that may arrive before the round's
/// intake message. It is not a round or an assignment; it only preserves the
/// authenticated source version so intake can create the round terminal.
/// </summary>
public sealed class MatchingCancellationRecord
{
    public Guid TripId { get; init; }
    public int MatchingRound { get; init; }
    public long SourceVersion { get; set; }
    public string Reason { get; set; } = "";
    public Guid MessageId { get; set; }
    public DateTime ReceivedAt { get; set; }
}

public sealed class MatchingReceiptRecord
{
    public Guid MessageId { get; init; }
    public Guid TripId { get; init; }
    public int MatchingRound { get; init; }
    public string MessageFingerprint { get; init; } = "";
    public string Result { get; init; } = "ACCEPTED";
    public DateTime AcceptedAt { get; init; }
}

public sealed class MatchingStageRecord
{
    public Guid TripId { get; init; }
    public int MatchingRound { get; init; }
    public int StageNo { get; init; }
    public string Status { get; set; } = "OPEN";
    public int StartOrdinal { get; init; }
    public int CandidateCount { get; init; }
    public string PolicyJson { get; init; } = "";
    public string SnapshotJson { get; init; } = "";
    public DateTime EvaluatedAt { get; init; }
    public DateTime UpdatedAt { get; set; }
    public long OpenedRevision { get; init; }
}

/// <summary>Local outgoing intent and delivery metadata; publication remains disabled.</summary>
public sealed class MatchingOutboxRecord
{
    public Guid MessageId { get; init; }
    public Guid TripId { get; init; }
    public int MatchingRound { get; init; }
    public string MessageType { get; init; } = "MatchingFailed";
    public string EnvelopeJson { get; init; } = "";
    public DateTime CreatedAt { get; init; }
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
