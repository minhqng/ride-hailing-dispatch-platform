using Matching.Domain;

namespace Matching.Tests;

// Pure Slice-2 domain proofs (§59): snapshot construction, ordinal density,
// reservation-identity shape, ledger/snapshot equality, empty snapshot,
// input validation, duplicate-candidate rejection. No property-testing
// dependency; fixed deterministic fixtures.
public sealed class MatchingRoundSnapshotTests
{
    private static readonly DateTime T0 = Slice2Builders.T0.UtcDateTime;
    private static readonly MatchingPolicy Policy = Slice2Builders.Policy();

    [Fact]
    public void Create_PreservesRankedOrderAsDenseOrdinals()
    {
        var ranked = new[]
        {
            Slice2Builders.Ranked("D-near", 100, 0),
            Slice2Builders.Ranked("D-mid", 200, 1),
            Slice2Builders.Ranked("D-far", 300, 2),
        };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked);

        Assert.Equal(new[] { 0, 1, 2 }, snapshot.Candidates.Select(c => c.Ordinal).ToArray());
        Assert.Equal(new[] { "D-near", "D-mid", "D-far" }, snapshot.Candidates.Select(c => c.DriverId).ToArray());
    }

    [Fact]
    public void Create_CarriesPolicyDeterminantsAndEvaluatedAt()
    {
        var ranked = new[] { Slice2Builders.Ranked("D1", 100, 0, version: 0) };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 3, Policy, T0, ranked);

        Assert.Equal(3, snapshot.MatchingRound);
        Assert.Equal(MatchingPolicy.SupportedVersion, snapshot.RankingConfigVersion);
        Assert.Equal(T0, snapshot.EvaluatedAtUtc);
        Assert.Equal(Policy.RadiusMeters, snapshot.RadiusMeters);
        Assert.Equal(Policy.CandidateBudget, snapshot.CandidateBudget);
        Assert.Equal(Policy.FreshnessThreshold.TotalSeconds, snapshot.FreshnessThresholdSeconds);
        Assert.Equal(Policy.RequiredCapability, snapshot.RequiredCapability);
        // Version 0 is valid per the W4/Slice-1 contract: carried, never defaulted.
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
        // One driver maps to at most one logical attempt in the immutable
        // initial sequence: a duplicate is a construction defect, and no DB
        // uniqueness constraint is needed to catch it here.
        var ranked = new[]
        {
            Slice2Builders.Ranked("D1", 100, 0),
            Slice2Builders.Ranked("D1", 200, 1),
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
        // Attempt shape invariant at the domain level: N candidates map to N
        // distinct logical positions; the service mints one GUID per position
        // and enforces distinctness (covered against PostgreSQL in P2/P10).
        var ranked = new[]
        {
            Slice2Builders.Ranked("D1", 100, 0),
            Slice2Builders.Ranked("D2", 200, 1),
        };

        var snapshot = MatchingRoundSnapshot.Create(Guid.NewGuid(), 0, Policy, T0, ranked);

        Assert.Equal(2, snapshot.Candidates.Count);
        Assert.Equal(2, snapshot.Candidates.Select(c => c.Ordinal).Distinct().Count());
        Assert.Equal(2, snapshot.Candidates.Select(c => c.DriverId).Distinct(StringComparer.Ordinal).Count());
    }
}
