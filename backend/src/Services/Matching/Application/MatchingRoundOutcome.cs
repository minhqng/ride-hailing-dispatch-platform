namespace Matching.Application;

/// <summary>
/// One stable READY attempt as returned to callers: logical position,
/// driver, durable reservation identity, and observed Driver version.
/// </summary>
public sealed record MatchingAttemptView(
    int Ordinal,
    string DriverId,
    Guid ReservationId,
    int ObservedDriverVersion);

/// <summary>
/// Minimal typed outcomes for the Slice-2 application service. No HTTP, no
/// general result framework. Cancellation propagates as
/// <see cref="OperationCanceledException"/>, never as an outcome. Unexpected
/// invariants and bug-class database errors stay loud (exceptions), never
/// mapped to these outcomes.
/// </summary>
public abstract record MatchingRoundOutcome
{
    /// <summary>
    /// The canonical persisted round: frozen snapshot determinants plus the
    /// stable READY attempt sequence. Returned for both first persistence and
    /// replay, so both callers observe the same identities.
    /// </summary>
    public sealed record CanonicalRound(
        Guid TripId,
        int MatchingRound,
        string Status,
        string RankingConfigVersion,
        DateTime EvaluatedAtUtc,
        double RadiusMeters,
        int CandidateBudget,
        double FreshnessThresholdSeconds,
        string? RequiredCapability,
        IReadOnlyList<MatchingAttemptView> Attempts) : MatchingRoundOutcome;

    /// <summary>
    /// Slice-1 reported a bounded scan that hit its hard limit: partial raw
    /// candidates, truthfully truncated. Nothing durable was written; retry
    /// is allowed. Never terminal, never NO_DRIVER.
    /// </summary>
    public sealed record DiscoveryIncomplete(int ScannedMembers) : MatchingRoundOutcome;

    /// <summary>
    /// A dependency is unavailable (Redis discovery, or PostgreSQL
    /// connection/shutdown/timeout failure). The requested operation could
    /// not be confirmed: pre-effect failures (before any write began) wrote
    /// nothing, but a failure around commit observation or canonical reload
    /// leaves the durable effect UNKNOWN — the round may already be durable.
    /// This outcome never promises zero durable write and never fabricates
    /// an identity. Recovery is always retry of the SAME logical
    /// <c>(tripId, matchingRound)</c> command, which load-first converges to
    /// the persisted canonical winner when one exists. Reason is a stable
    /// <c>degraded:*</c> token, never SQL text or exception detail.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : MatchingRoundOutcome;

    /// <summary>
    /// The supplied command failed validation before any side effect
    /// (empty tripId, negative round, non-finite/out-of-range pickup).
    /// </summary>
    public sealed record ValidationFailure(string Reason) : MatchingRoundOutcome;
}
