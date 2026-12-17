namespace Matching.Application;

/// <summary>
/// One stable READY attempt as returned to callers: position, driver, durable reservation
/// identity and observed Driver version.
/// </summary>
public sealed record MatchingAttemptView(
    int Ordinal,
    string DriverId,
    Guid ReservationId,
    int ObservedDriverVersion);

/// <summary>
/// Typed outcomes for the round service. Cancellation propagates as
/// <see cref="OperationCanceledException"/>; unexpected invariants and bug-class database errors
/// stay loud.
/// </summary>
public abstract record MatchingRoundOutcome
{
    /// <summary>
    /// The canonical persisted round, returned for both first persistence and replay.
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
    /// The scan hit its hard limit: truncated candidates, nothing written, retry allowed. Never
    /// NO_DRIVER.
    /// </summary>
    public sealed record DiscoveryIncomplete(int ScannedMembers) : MatchingRoundOutcome;

    /// <summary>
    /// A dependency is unavailable (Redis, or PostgreSQL connection/shutdown/timeout). Pre-write
    /// failures wrote nothing, but a failure around commit or reload leaves the effect unknown:
    /// the round may already be durable. Recovery is retrying the same <c>(tripId,
    /// matchingRound)</c>, which converges to the persisted winner. Reason is a stable
    /// <c>degraded:*</c> token, never SQL text.
    /// </summary>
    public sealed record DependencyUnavailable(string Reason) : MatchingRoundOutcome;

    /// <summary>
    /// The command failed validation before any side effect (empty tripId, negative round,
    /// invalid pickup).
    /// </summary>
    public sealed record ValidationFailure(string Reason) : MatchingRoundOutcome;
}
