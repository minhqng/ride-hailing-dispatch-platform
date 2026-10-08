using System.Globalization;
using Matching.Domain;

namespace Matching.Tests;

// B-W05-06: ranking v1 determinism. Total order from (distance, driverId-ordinal) only.
public sealed class RankerTests
{
    private static DriverCandidate C(string id, double dist) =>
        new(id, dist, "AVAILABLE", 7, new DateTime(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc), null);

    private static string OrderOf(IReadOnlyList<RankedCandidate> ranked) =>
        string.Join(",", ranked.Select(r => r.Candidate.DriverId));

    [Fact]
    public void ShuffledInputs_SameCanonicalOrder()
    {
        var ordered = new[] { C("D1", 100), C("D2", 200), C("D3", 300) };
        var shuffled = new[] { C("D3", 300), C("D1", 100), C("D2", 200) };
        var reversed = new[] { C("D3", 300), C("D2", 200), C("D1", 100) };

        Assert.Equal("D1,D2,D3", OrderOf(CandidateRanker.Rank(ordered, 10)));
        Assert.Equal("D1,D2,D3", OrderOf(CandidateRanker.Rank(shuffled, 10)));
        Assert.Equal("D1,D2,D3", OrderOf(CandidateRanker.Rank(reversed, 10)));
    }

    [Fact]
    public void DistanceTie_DriverIdOrdinalTieBreak()
    {
        // "D10" sorts before "D2" ordinally — byte order, not numeric, not culture.
        var input = new[] { C("D2", 100), C("D10", 100), C("D1", 100) };
        Assert.Equal("D1,D10,D2", OrderOf(CandidateRanker.Rank(input, 10)));
    }

    [Fact]
    public void ThreeEqualDistances_TotalStableOrder()
    {
        var a = new[] { C("Db", 50), C("Dc", 50), C("Da", 50) };
        var b = new[] { C("Dc", 50), C("Da", 50), C("Db", 50) };
        Assert.Equal(OrderOf(CandidateRanker.Rank(a, 10)), OrderOf(CandidateRanker.Rank(b, 10)));
        Assert.Equal("Da,Db,Dc", OrderOf(CandidateRanker.Rank(a, 10)));
    }

    [Fact]
    public void Budget_TruncatesAfterOrdering()
    {
        var input = new[] { C("D3", 300), C("D1", 100), C("D2", 200) };
        var ranked = CandidateRanker.Rank(input, 2);
        Assert.Equal("D1,D2", OrderOf(ranked));
        Assert.Equal(new[] { 0, 1 }, ranked.Select(r => r.Rank).ToArray());
    }

    [Fact]
    public void OtherCulture_SameOrder()
    {
        var input = new[] { C("D2", 150.5), C("D1", 100.25) };
        string before;
        string after;
        var current = CultureInfo.CurrentCulture;
        try
        {
            before = OrderOf(CandidateRanker.Rank(input, 10));
            CultureInfo.CurrentCulture = new CultureInfo("fr-FR");
            after = OrderOf(CandidateRanker.Rank(input, 10));
        }
        finally
        {
            CultureInfo.CurrentCulture = current;
        }

        Assert.Equal("D1,D2", before);
        Assert.Equal(before, after);
    }

    [Fact]
    public void NonFiniteDistance_RejectedLoud()
    {
        Assert.Throws<ArgumentException>(() => CandidateRanker.Rank(new[] { C("D1", double.NaN) }, 10));
        Assert.Throws<ArgumentException>(() => CandidateRanker.Rank(new[] { C("D1", double.PositiveInfinity) }, 10));
    }

    [Fact]
    public void NonPositiveBudget_Rejected()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => CandidateRanker.Rank(new[] { C("D1", 1) }, 0));
    }

    [Fact]
    public void FiveHundredCandidates_Deterministic()
    {
        var rng = new Random(42);
        var drivers = Enumerable.Range(0, 500)
            .Select(i => C($"D{i:D4}", rng.NextDouble() * 2000))
            .ToList();
        var shuffled = drivers.OrderBy(_ => rng.Next()).ToList();

        var first = CandidateRanker.Rank(drivers, 500);
        var second = CandidateRanker.Rank(shuffled, 500);
        Assert.Equal(first.Select(r => r.Candidate.DriverId), second.Select(r => r.Candidate.DriverId));

        // Total order: ranks dense, distances non-decreasing along the order.
        Assert.Equal(Enumerable.Range(0, 500), first.Select(r => r.Rank));
        var dists = first.Select(r => r.Candidate.DistanceMeters).ToArray();
        for (int i = 1; i < dists.Length; i++)
            Assert.True(dists[i] >= dists[i - 1]);
    }
}
