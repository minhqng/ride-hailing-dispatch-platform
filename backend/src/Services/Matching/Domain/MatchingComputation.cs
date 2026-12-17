namespace Matching.Domain;

/// <summary>
/// Bounded per-computation counters. Dimensions are outcome classes only, never driverId, tripId,
/// reservationId or raw coordinates. Durations are measured by the caller.
/// </summary>
public sealed record DiscoveryCounters(
    int Discovered,
    int Eligible,
    int StaleExcluded,
    int FutureExcluded,
    int WrongStatusExcluded,
    int InvalidVersionExcluded,
    int InvalidTimestampExcluded,
    int CapabilityExcluded,
    int CorruptExcluded);

/// <summary>
/// One pure candidate computation: raw discovered members plus one frozen
/// <see cref="MatchingComputationResult.EvaluatedAtUtc"/> produce the canonical ranked list,
/// exclusion counters and debug explanations.
///
/// No I/O and no clock reads: the caller supplies <paramref name="evaluatedAtUtc"/> once (UTC)
/// and it is reused for every freshness decision. An empty eligible list means no eligible
/// candidates in this scope, never terminal NO_DRIVER.
/// </summary>
public static class MatchingComputation
{
    public static MatchingComputationResult Compute(
        IReadOnlyList<RawCandidate> discovered,
        int corruptExcluded,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc)
    {
        ArgumentNullException.ThrowIfNull(discovered);
        ArgumentNullException.ThrowIfNull(policy);
        policy.ThrowIfInvalid();
        if (evaluatedAtUtc == default)
            throw new ArgumentException("An explicit evaluation instant is required.", nameof(evaluatedAtUtc));

        var eligible = new List<DriverCandidate>();
        int stale = 0, future = 0, wrongStatus = 0, invalidVersion = 0, invalidTs = 0, capability = 0;

        foreach (var raw in discovered)
        {
            switch (CandidateEligibility.Evaluate(raw, policy, evaluatedAtUtc))
            {
                case EligibilityOutcome.Eligible:
                    eligible.Add(CandidateEligibility.ToCandidate(raw));
                    break;
                case EligibilityOutcome.StaleLocation: stale++; break;
                case EligibilityOutcome.FutureLocation: future++; break;
                case EligibilityOutcome.WrongStatus: wrongStatus++; break;
                case EligibilityOutcome.InvalidVersion: invalidVersion++; break;
                case EligibilityOutcome.InvalidCapturedAt: invalidTs++; break;
                case EligibilityOutcome.CapabilityMismatch: capability++; break;
            }
        }

        var ranked = CandidateRanker.Rank(eligible, policy.CandidateBudget);
        var explanations = ranked
            .Select(r => new CandidateExplanation(
                r.Candidate.DriverId,
                r.Rank,
                r.Candidate.DistanceMeters,
                r.Candidate.ObservedDriverVersion ?? -1,
                r.Candidate.LocationCapturedAtUtc ?? DateTime.UnixEpoch))
            .ToList();

        return new MatchingComputationResult(
            evaluatedAtUtc,
            ranked,
            new DiscoveryCounters(
                discovered.Count + corruptExcluded,
                ranked.Count,
                stale, future, wrongStatus, invalidVersion, invalidTs, capability, corruptExcluded),
            explanations);
    }
}

/// <summary>Pure computation output: frozen instant, canonical order, counters, explanations.</summary>
public sealed record MatchingComputationResult(
    DateTime EvaluatedAtUtc,
    IReadOnlyList<RankedCandidate> Ranked,
    DiscoveryCounters Counters,
    IReadOnlyList<CandidateExplanation> Explanations);
