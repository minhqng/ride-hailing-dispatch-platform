namespace Matching.Domain;

/// <summary>
/// One frozen candidate entry inside a persisted matching-round snapshot
/// (Slice 2). Evidence only: preserves the ranked order and the determinants
/// that produced it. Carries no reservationId and no attempt status —
/// those live in the attempt ledger (<c>matching_attempts</c>), which is the
/// future W6 resume source. The snapshot is consulted as evidence only.
/// </summary>
public sealed record CandidateSnapshotEntry(
    int Ordinal,
    string DriverId,
    double DistanceMeters,
    int ObservedDriverVersion,
    DateTime LocationCapturedAtUtc,
    string? Capability);

/// <summary>
/// Frozen ranking evidence for one logical <c>(tripId, matchingRound)</c>
/// (Slice 2). Immutable once first persisted: sequential replay never
/// recomputes it and a concurrent loser never overwrites it.
/// Only determinants that influenced selection are stored — no query
/// durations, latencies, host names, trace/correlation IDs, or raw errors.
/// </summary>
public sealed record MatchingRoundSnapshot(
    Guid TripId,
    int MatchingRound,
    string RankingConfigVersion,
    DateTime EvaluatedAtUtc,
    double RadiusMeters,
    int CandidateBudget,
    double FreshnessThresholdSeconds,
    string? RequiredCapability,
    IReadOnlyList<CandidateSnapshotEntry> Candidates)
{
    /// <summary>
    /// Builds the frozen snapshot from a ranked computation result.
    /// Preserves ranked order as dense 0-based ordinals. Rejects duplicate
    /// driver IDs loudly: with an immutable initial sequence, a duplicate
    /// driver row is a construction defect, not a state to persist.
    /// </summary>
    public static MatchingRoundSnapshot Create(
        Guid tripId,
        int matchingRound,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc,
        IReadOnlyList<RankedCandidate> ranked)
    {
        ArgumentNullException.ThrowIfNull(policy);
        ArgumentNullException.ThrowIfNull(ranked);
        if (tripId == Guid.Empty)
            throw new ArgumentException("A non-empty trip id is required.", nameof(tripId));
        if (matchingRound < 0)
            throw new ArgumentOutOfRangeException(nameof(matchingRound), matchingRound, "Matching round must be non-negative.");
        if (evaluatedAtUtc == default)
            throw new ArgumentException("An explicit evaluation instant is required.", nameof(evaluatedAtUtc));

        var seen = new HashSet<string>(StringComparer.Ordinal);
        var entries = new List<CandidateSnapshotEntry>(ranked.Count);
        foreach (var r in ranked)
        {
            if (!seen.Add(r.Candidate.DriverId))
                throw new InvalidOperationException(
                    $"Duplicate candidate driver '{r.Candidate.DriverId}' in round proposal; one driver maps to at most one logical attempt.");
            if (r.Candidate.ObservedDriverVersion is not { } version || version < 0)
                throw new InvalidOperationException(
                    $"Candidate '{r.Candidate.DriverId}' has no valid observed driver version; versions are never invented.");
            entries.Add(new CandidateSnapshotEntry(
                entries.Count,
                r.Candidate.DriverId,
                r.Candidate.DistanceMeters,
                version,
                r.Candidate.LocationCapturedAtUtc ?? evaluatedAtUtc,
                r.Candidate.Capability));
        }

        return new MatchingRoundSnapshot(
            tripId,
            matchingRound,
            policy.RankingConfigVersion,
            DateTime.SpecifyKind(evaluatedAtUtc, DateTimeKind.Utc),
            policy.RadiusMeters,
            policy.CandidateBudget,
            policy.FreshnessThreshold.TotalSeconds,
            policy.RequiredCapability,
            entries);
    }
}
