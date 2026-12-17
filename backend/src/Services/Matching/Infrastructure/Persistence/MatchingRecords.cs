namespace Matching.Infrastructure.Persistence;

/// <summary>Matching-local round vocabulary.</summary>
public static class MatchingRoundStatuses
{
    public const string Processing = "PROCESSING";
    public const string Reserved = "RESERVED";
    public const string NoDriver = "NO_DRIVER";
    public const string Cancelled = "CANCELLED";
}

/// <summary>
/// Durable attempt vocabulary. <c>READY</c> is persisted but unclaimed; <c>IN_FLIGHT</c> is
/// durable execution intent; <c>UNKNOWN</c> is durable uncertainty (never auto-resolved to
/// rejection); <c>RESERVED</c> and <c>REJECTED</c> are conclusive terminal states. Production
/// code mutates only READY→IN_FLIGHT and IN_FLIGHT→UNKNOWN.
/// </summary>
public static class MatchingAttemptStatuses
{
    public const string Ready = "READY";
    public const string InFlight = "IN_FLIGHT";
    public const string Unknown = "UNKNOWN";
    public const string Reserved = "RESERVED";
    public const string Rejected = "REJECTED";
}

/// <summary>
/// One durable matching round per logical <c>(tripId, matchingRound)</c>. Trip owns the current
/// <c>matchingRound</c>; Matching receives it as command data and never writes the Trip DB or
/// references its tables. Legacy ranking evidence is immutable; progressive ranking evidence
/// lives in stage snapshots.
/// </summary>
public sealed class MatchingRoundRecord
{
    public bool Progressive { get; private set; }
    public int CurrentStage { get; private set; } = -1;
    public long WorkflowRevision { get; private set; }
    public bool CancelRequested { get; private set; }
    public long? CancellationSourceVersion { get; private set; }
    public Guid? WinningReservationId { get; private set; }
    public string? SelectedDriverId { get; private set; }
    public Guid? ResultIdentity { get; private set; }
    public Guid TripId { get; private set; }

    public int MatchingRound { get; private set; }

    public string Status { get; private set; } = MatchingRoundStatuses.Processing;

    public string RankingConfigVersion { get; private set; } = string.Empty;

    /// <summary>
    /// The single frozen evaluation instant captured before discovery; the only timestamp used
    /// for freshness. <see cref="CreatedAt"/>/<see cref="UpdatedAt"/> never are.
    /// </summary>
    public DateTime EvaluatedAt { get; private set; }

    public double RadiusMeters { get; private set; }

    public int CandidateBudget { get; private set; }

    public double FreshnessThresholdSeconds { get; private set; }

    public string? RequiredCapability { get; private set; }

    /// <summary>
    /// Frozen snapshot document (jsonb). Determinism lives in the ordered candidates and
    /// determinants, not in raw JSON bytes.
    /// </summary>
    public string SnapshotJson { get; private set; } = string.Empty;

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    public ICollection<MatchingAttemptRecord> Attempts { get; private set; } = new List<MatchingAttemptRecord>();

    // EF Core materialization only.
    private MatchingRoundRecord()
    {
    }

    internal void EnableProgressive() => Progressive = true;

    internal void OpenStage(int stage, DateTime now)
    {
        if (!Progressive || Status != MatchingRoundStatuses.Processing || CancelRequested || stage != CurrentStage + 1 || stage > 2)
            throw new InvalidOperationException("Invalid progressive stage transition.");
        CurrentStage = stage;
        WorkflowRevision++;
        UpdatedAt = now;
    }

    internal void CompleteWithoutDriver(Guid result, DateTime now)
    {
        if (!Progressive || CurrentStage != 2 || CancelRequested || Status != MatchingRoundStatuses.Processing)
            throw new InvalidOperationException("Invalid NO_DRIVER transition.");
        Status = MatchingRoundStatuses.NoDriver;
        ResultIdentity = result;
        WorkflowRevision++;
        UpdatedAt = now;
    }

    internal void ObserveCancellation(long sourceVersion, DateTime now)
    {
        if (CancellationSourceVersion >= sourceVersion) return;
        CancelRequested = true;
        CancellationSourceVersion = sourceVersion;
        WorkflowRevision++;
        UpdatedAt = now;
    }

    /// <summary>
    /// Terminal cancellation is legal only after the Trip fact is durably observed and no
    /// in-flight/UNKNOWN attempt still needs reconciliation; the caller enforces both.
    /// </summary>
    internal void Cancel(DateTime now)
    {
        if (!Progressive || Status != MatchingRoundStatuses.Processing || !CancelRequested)
            throw new InvalidOperationException("Invalid progressive cancellation transition.");
        Status = MatchingRoundStatuses.Cancelled;
        WorkflowRevision++;
        UpdatedAt = now;
    }

    internal void BumpWorkflowRevision(DateTime now)
    {
        WorkflowRevision++;
        UpdatedAt = now;
    }

    public static MatchingRoundRecord Create(
        Guid tripId,
        int matchingRound,
        string rankingConfigVersion,
        DateTime evaluatedAtUtc,
        double radiusMeters,
        int candidateBudget,
        double freshnessThresholdSeconds,
        string? requiredCapability,
        string snapshotJson,
        DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(rankingConfigVersion);
        ArgumentException.ThrowIfNullOrWhiteSpace(snapshotJson);

        return new MatchingRoundRecord
        {
            TripId = tripId,
            MatchingRound = matchingRound,
            Status = MatchingRoundStatuses.Processing,
            RankingConfigVersion = rankingConfigVersion,
            EvaluatedAt = DateTime.SpecifyKind(evaluatedAtUtc, DateTimeKind.Utc),
            RadiusMeters = radiusMeters,
            CandidateBudget = candidateBudget,
            FreshnessThresholdSeconds = freshnessThresholdSeconds,
            RequiredCapability = requiredCapability,
            SnapshotJson = snapshotJson,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            UpdatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}

/// <summary>
/// One durable logical attempt position inside a round. Ordinal is dense <c>0..N-1</c> in frozen
/// ranked order and never remapped. <c>ReservationId</c> is minted once per attempt and stable
/// after commit. <c>ObservedDriverVersion</c> is carried verbatim from the projection for the
/// later expectedVersion.
/// </summary>
public sealed class MatchingAttemptRecord
{
    public int StageNo { get; private set; }
    internal void OwnStage(int stage) => StageNo = stage;
    public Guid TripId { get; private set; }

    public int MatchingRound { get; private set; }

    public int Ordinal { get; private set; }

    public string DriverId { get; private set; } = string.Empty;

    public Guid ReservationId { get; private set; }

    public int ObservedDriverVersion { get; private set; }

    public string Status { get; private set; } = MatchingAttemptStatuses.Ready;

    public DateTime CreatedAt { get; private set; }

    /// <summary>
    /// Last durable workflow mutation instant; starts at <see cref="CreatedAt"/> and advances on
    /// every status transition. Never used for freshness or ranking.
    /// </summary>
    public DateTime UpdatedAt { get; private set; }

    // EF Core materialization only.
    private MatchingAttemptRecord()
    {
    }

    public static MatchingAttemptRecord Create(
        Guid tripId,
        int matchingRound,
        int ordinal,
        string driverId,
        Guid reservationId,
        int observedDriverVersion,
        DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);

        return new MatchingAttemptRecord
        {
            TripId = tripId,
            MatchingRound = matchingRound,
            Ordinal = ordinal,
            DriverId = driverId,
            ReservationId = reservationId,
            ObservedDriverVersion = observedDriverVersion,
            Status = MatchingAttemptStatuses.Ready,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            UpdatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}
