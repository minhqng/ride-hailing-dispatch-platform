using Matching.Domain;

namespace Matching.Tests;

// Pure end-to-end computation: raws + frozen instant → canonical order, counters, explanations.
public sealed class ComputationTests
{
    private static readonly DateTime T0 = new(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc);
    private static readonly MatchingPolicy Policy = MatchingPolicy.Default with
    {
        RadiusMeters = 2000,
        CandidateBudget = 2,
        FreshnessThreshold = TimeSpan.FromSeconds(60),
    };

    private static RawCandidate Raw(string id, double dist, string status = "AVAILABLE", int? version = 7, int ageSeconds = 10) =>
        new(id, dist, status, version, T0.AddSeconds(-ageSeconds), null);

    [Fact]
    public void Compute_OrdersFiltersCountsAndExplains()
    {
        var discovered = new[]
        {
            Raw("D3", 300),
            Raw("D1", 100),
            Raw("D2", 200),
            Raw("DX", 50, status: "RESERVED"),   // closer but ineligible: ranking cannot rescue it
            Raw("DS", 60, ageSeconds: 600),     // closer but stale
            Raw("DV", 70, version: null),       // closer but version unknown: never invented
        };

        var result = MatchingComputation.Compute(discovered, corruptExcluded: 1, Policy, T0);

        Assert.Equal(T0, result.EvaluatedAtUtc);
        Assert.Equal(new[] { "D1", "D2" }, result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
        Assert.Equal(7, result.Counters.Discovered);
        Assert.Equal(2, result.Counters.Eligible);
        Assert.Equal(1, result.Counters.WrongStatusExcluded);
        Assert.Equal(1, result.Counters.StaleExcluded);
        Assert.Equal(1, result.Counters.InvalidVersionExcluded);
        Assert.Equal(1, result.Counters.CorruptExcluded);

        // Explanations mirror the canonical order with evidence, no secrets.
        Assert.Equal(result.Ranked.Select(r => r.Candidate.DriverId), result.Explanations.Select(e => e.DriverId));
        Assert.Equal(new[] { 0, 1 }, result.Explanations.Select(e => e.Rank).ToArray());
        Assert.Equal(100, result.Explanations[0].DistanceMeters);
    }

    [Fact]
    public void Compute_EmptyValidSet_IsNotTerminal()
    {
        // No eligible candidates in scope is a diagnostic empty result.
        // Terminal NO_DRIVER requires staged S0/S1/S2 exhaustion (future work).
        var result = MatchingComputation.Compute(Array.Empty<RawCandidate>(), 0, Policy, T0);
        Assert.Empty(result.Ranked);
        Assert.Empty(result.Explanations);
        Assert.Equal(T0, result.EvaluatedAtUtc);
    }

    [Fact]
    public void Compute_RequiresExplicitInstant()
    {
        Assert.Throws<ArgumentException>(() => MatchingComputation.Compute(Array.Empty<RawCandidate>(), 0, Policy, default));
    }

    [Fact]
    public void Compute_RejectsInvalidPolicy()
    {
        var bad = Policy with { CandidateBudget = 0 };
        Assert.Throws<InvalidOperationException>(() => MatchingComputation.Compute(Array.Empty<RawCandidate>(), 0, bad, T0));
    }
}
