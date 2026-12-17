using Matching.Api;
using Matching.Infrastructure;

namespace Matching.Tests;

public sealed class MatchingBoundaryTests
{
    [Fact]
    public void DbOptions_OwnsMatchingDbOnly()
    {
        var opt = new MatchingDbOptions();
        Assert.Equal("matching_db", opt.Database);
        Assert.Equal("matching_app", opt.Username);
        Assert.DoesNotContain("driver_db", opt.ConnectionString);
    }

    [Fact]
    public void RedisOptions_HasEndpoint()
    {
        var opt = new MatchingRedisOptions();
        Assert.Contains("6379", opt.Endpoint);
    }

    [Fact]
    public void FixtureContract_HasRequiredShape()
    {
        var c = new MatchingSummaryContract("t1", 1, "S0", "PROCESSING");
        Assert.Equal("t1", c.TripId);
        Assert.Equal(1, c.MatchingRound);
    }
}
