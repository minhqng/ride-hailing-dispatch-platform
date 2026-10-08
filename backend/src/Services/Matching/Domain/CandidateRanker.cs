namespace Matching.Domain;

/// <summary>
/// Deterministic ranking v1 (B-W05-03): distance ascending, then driverId
/// ascending with ordinal comparison as the total tie-break (01 §7.3).
/// Same eligible set + same policy → same order (RHI-015).
///
/// Deliberately v1-minimal: no ETA/idle/freshness-penalty weights (00 §4.5.5
/// lists them as MAY). Those arrive as later rankingConfigVersion values
/// with their own fixtures, never as silent v1 edits.
///
/// Total ordering depends on nothing ambient: not Redis enumeration, not
/// dictionary iteration, not row order, not CurrentCulture, not scheduling.
/// </summary>
public static class CandidateRanker
{
    /// <summary>
    /// Orders <paramref name="eligible"/> canonically and truncates to
    /// <paramref name="budget"/> AFTER ordering. Non-finite distances are a
    /// programming/parse defect and stay loud (never silently ranked).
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
