using Matching.Domain;

namespace Matching.Tests;

public sealed class MatchingRoundSnapshotTests
{
    private static readonly DateTime T0 = MatchingTestBuilders.T0.UtcDateTime;
    private static readonly MatchingPolicy Policy = MatchingTestBuilders.Policy();

    [Fact]
    public void Create_PreservesRankedOrderAsDenseOrdinals()
    {
        var ranked = new[]
        {
            MatchingTestBuilders.Ranked("D-near", 100, 0),
            MatchingTestBuilders.Ranked("D-mid", 200, 1),
            MatchingTestBuilders.Ranked("D-far", 300, 2),
        };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked);

        Assert.Equal(new[] { 0, 1, 2 }, snapshot.Candidates.Select(c => c.Ordinal).ToArray());
        Assert.Equal(new[] { "D-near", "D-mid", "D-far" }, snapshot.Candidates.Select(c => c.DriverId).ToArray());
    }

    [Fact]
    public void Create_CarriesPolicyDeterminantsAndEvaluatedAt()
    {
        var ranked = new[] { MatchingTestBuilders.Ranked("D1", 100, 0, version: 0) };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 3, Policy, T0, ranked);

        Assert.Equal(3, snapshot.MatchingRound);
        Assert.Equal(MatchingPolicy.SupportedVersion, snapshot.RankingConfigVersion);
        Assert.Equal(T0, snapshot.EvaluatedAtUtc);
        Assert.Equal(Policy.RadiusMeters, snapshot.RadiusMeters);
        Assert.Equal(Policy.CandidateBudget, snapshot.CandidateBudget);
        Assert.Equal(Policy.FreshnessThreshold.TotalSeconds, snapshot.FreshnessThresholdSeconds);
        Assert.Equal(Policy.RequiredCapability, snapshot.RequiredCapability);
        Assert.Equal(0, snapshot.Candidates[0].ObservedDriverVersion);
        Assert.Equal(100, snapshot.Candidates[0].DistanceMeters);
    }

    [Fact]
    public void Create_EmptyRankedSet_YieldsEmptySnapshot()
    {
        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, Array.Empty<RankedCandidate>());

        Assert.Empty(snapshot.Candidates);
    }

    [Fact]
    public void Create_RejectsEmptyTripId()
    {
        Assert.Throws<ArgumentException>(() =>
            MatchingRoundSnapshot.Create(Guid.Empty, 0, Policy, T0, Array.Empty<RankedCandidate>()));
    }

    [Fact]
    public void Create_RejectsNegativeRound()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            MatchingRoundSnapshot.Create(Guid.NewGuid(), -1, Policy, T0, Array.Empty<RankedCandidate>()));
    }

    [Fact]
    public void Create_RejectsDuplicateDriverId()
    {
        var ranked = new[]
        {
            MatchingTestBuilders.Ranked("D1", 100, 0),
            MatchingTestBuilders.Ranked("D1", 200, 1),
        };

        Assert.Throws<InvalidOperationException>(() =>
            MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked));
    }

    [Fact]
    public void Create_RejectsMissingObservedVersion()
    {
        var ranked = new[]
        {
            new RankedCandidate(
                new DriverCandidate("D1", 100, "AVAILABLE", null, T0.AddSeconds(-10), null), 0),
        };

        // Versions are never invented: a missing version fails loudly instead
        // of defaulting (which would corrupt future expectedVersion use).
        Assert.Throws<InvalidOperationException>(() =>
            MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked));
    }

    [Fact]
    public void RankedInput_DistinctReservationPerCandidateShape()
    {
        var ranked = new[]
        {
            MatchingTestBuilders.Ranked("D1", 100, 0),
            MatchingTestBuilders.Ranked("D2", 200, 1),
        };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked);

        Assert.Equal(2, snapshot.Candidates.Count);
        Assert.Equal(2, snapshot.Candidates.Select(c => c.Ordinal).Distinct().Count());
        Assert.Equal(2, snapshot.Candidates.Select(c => c.DriverId).Distinct(StringComparer.Ordinal).Count());
    }
}
