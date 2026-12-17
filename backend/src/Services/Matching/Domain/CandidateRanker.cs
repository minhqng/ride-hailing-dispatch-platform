namespace Matching.Domain;

/// <summary>
/// Deterministic ranking: distance ascending, then driverId ascending with ordinal comparison as
/// the total tie-break. Same eligible set and policy give the same order.
///
/// No ETA/idle/freshness weights; those would arrive as a new rankingConfigVersion, never as
/// silent edits. The ordering depends on nothing ambient: not Redis enumeration, dictionary
/// iteration, row order, CurrentCulture or scheduling.
/// </summary>
public static class CandidateRanker
{
    /// <summary>
    /// Orders <paramref name="eligible"/> canonically and truncates to <paramref name="budget"/>
    /// after ordering. Non-finite distances are a defect and stay loud.
    /// </summary>
    public static IReadOnlyList<RankedCandidate> Rank(IReadOnlyList<DriverCandidate> eligible, int budget)
    {
        ArgumentNullException.ThrowIfNull(eligible);
        if (budget <= 0)
            throw new ArgumentOutOfRangeException(nameof(budget), budget, "Budget must be positive.");

        foreach (var c in eligible)
        {
            if (double.IsNaN(c.DistanceMeters) || double.IsInfinity(c.DistanceMeters))
                throw new ArgumentException($"Candidate '{c.DriverId}' has a non-finite distance; malformed distances must be rejected before ranking.", nameof(eligible));
        }

        return eligible
            .OrderBy(c => c.DistanceMeters)
            .ThenBy(c => c.DriverId, StringComparer.Ordinal)
            .Take(budget)
            .Select((c, i) => new RankedCandidate(c, i))
            .ToList();
    }
}
