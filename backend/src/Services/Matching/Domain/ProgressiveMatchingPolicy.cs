namespace Matching.Domain;

/// <summary>Server-owned policy bundle, frozen at logical input acceptance.</summary>
public sealed record ProgressiveMatchingPolicy(string Version, MatchingPolicy S0, MatchingPolicy S1, MatchingPolicy S2)
{
    // Demo tuning: the two-tablet E2E runs with real GPS in different districts
    // of Hà Nội, so the stages cover 3/10/25 km instead of the production
    // 1/3/6 km. Keep this scoped to the demo build.
    public static ProgressiveMatchingPolicy Default => new("progressive-v1",
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 5 },
        MatchingPolicy.Default with { RadiusMeters = 10000, CandidateBudget = 10 },
        MatchingPolicy.Default with { RadiusMeters = 25000, CandidateBudget = 20 });

    public MatchingPolicy Stage(int stage) => stage switch
    {
        0 => S0, 1 => S1, 2 => S2,
        _ => throw new ArgumentOutOfRangeException(nameof(stage))
    };

    public void ThrowIfInvalid()
    {
        if (string.IsNullOrWhiteSpace(Version) || Version.Length > 64 || S0 is null || S1 is null || S2 is null)
            throw new InvalidOperationException("A bounded progressive policy identity and exactly S0/S1/S2 are required.");
        foreach (var policy in new[] { S0, S1, S2 }) policy.ThrowIfInvalid();
        if (S0.RadiusMeters >= S1.RadiusMeters || S1.RadiusMeters >= S2.RadiusMeters ||
            S0.CandidateBudget > S1.CandidateBudget || S1.CandidateBudget > S2.CandidateBudget ||
            S0.FreshnessThreshold > S1.FreshnessThreshold || S1.FreshnessThreshold > S2.FreshnessThreshold ||
            S0.MaxDiscoveryScan > S1.MaxDiscoveryScan || S1.MaxDiscoveryScan > S2.MaxDiscoveryScan ||
            S0.RequiredCapability != S1.RequiredCapability || S1.RequiredCapability != S2.RequiredCapability)
            throw new InvalidOperationException("Stages must widen monotonically with compatible capability and nondecreasing bounds.");
    }
}
