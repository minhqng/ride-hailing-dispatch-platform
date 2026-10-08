using Matching.Domain;

namespace Matching.Tests;

// B-W05-03: server policy is versioned, validated at startup, never request-controlled.
public sealed class MatchingPolicyTests
{
    [Fact]
    public void Default_IsValid()
    {
        var policy = MatchingPolicy.Default;
        Assert.Empty(policy.Validate());
        Assert.Equal("v1", policy.RankingConfigVersion);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-1)]
    [InlineData(double.NaN)]
    [InlineData(double.PositiveInfinity)]
    [InlineData(50001)]
    public void InvalidRadius_Fails(double radius)
    {
        var policy = MatchingPolicy.Default with { RadiusMeters = radius };
        Assert.NotEmpty(policy.Validate());
        Assert.Throws<InvalidOperationException>(() => policy.ThrowIfInvalid());
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-5)]
    [InlineData(1001)]
    public void InvalidBudget_Fails(int budget)
    {
        var policy = MatchingPolicy.Default with { CandidateBudget = budget };
        Assert.NotEmpty(policy.Validate());
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-1)]
    public void InvalidFreshness_FailsSeconds(double seconds)
    {
        var policy = MatchingPolicy.Default with { FreshnessThreshold = TimeSpan.FromSeconds(seconds) };
        Assert.NotEmpty(policy.Validate());
    }

    [Fact]
    public void Freshness_Over24h_Fails()
    {
        var policy = MatchingPolicy.Default with { FreshnessThreshold = TimeSpan.FromHours(25) };
        Assert.NotEmpty(policy.Validate());
    }

    [Theory]
    [InlineData("v2")]
    [InlineData("")]
    [InlineData("V1")]
    public void UnsupportedVersion_Fails(string version)
    {
        var policy = MatchingPolicy.Default with { RankingConfigVersion = version };
        Assert.NotEmpty(policy.Validate());
    }

    [Theory]
    [InlineData(" ")]
    [InlineData("x")]
    public void ValidCapability_Passes(string? capability)
    {
        // null (no constraint) and an explicit required capability are both valid shapes.
        var policy = MatchingPolicy.Default with { RequiredCapability = capability == "x" ? "standard" : null };
        Assert.Empty(policy.Validate());
    }

    [Fact]
    public void BlankCapability_Fails()
    {
        var policy = MatchingPolicy.Default with { RequiredCapability = "  " };
        Assert.NotEmpty(policy.Validate());
    }

    [Fact]
    public void FromEnvironment_FallsBackToValidDefault()
    {
        // Unknown environment in test host: must still produce a valid policy.
        // NOTE: this documents ABSENT-variable behavior only. Present-but-malformed
        // values must fail (see MalformedEnv_* below); absence and malformed are distinct.
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            ["MATCHING_RANKING_VERSION"] = null,
            ["MATCHING_RADIUS_METERS"] = null,
            ["MATCHING_CANDIDATE_BUDGET"] = null,
            ["MATCHING_FRESHNESS_SECONDS"] = null,
            ["MATCHING_REQUIRED_CAPABILITY"] = null,
            ["MATCHING_MAX_DISCOVERY_SCAN"] = null,
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.Empty(policy.Validate());
        Assert.Equal(MatchingPolicy.Default, policy);
    }

    [Theory]
    [InlineData("MATCHING_RADIUS_METERS", "abc")]
    [InlineData("MATCHING_RADIUS_METERS", "")]
    [InlineData("MATCHING_RADIUS_METERS", "12.5.6")]
    public void MalformedEnv_Radius_FailsStartupValidation(string name, string value)
    {
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            [name] = value,
            ["MATCHING_RANKING_VERSION"] = null,
            ["MATCHING_CANDIDATE_BUDGET"] = null,
            ["MATCHING_FRESHNESS_SECONDS"] = null,
            ["MATCHING_REQUIRED_CAPABILITY"] = null,
            ["MATCHING_MAX_DISCOVERY_SCAN"] = null,
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.NotEmpty(policy.Validate());
        Assert.Throws<InvalidOperationException>(() => policy.ThrowIfInvalid());
    }

    [Theory]
    [InlineData("MATCHING_CANDIDATE_BUDGET", "abc")]
    [InlineData("MATCHING_CANDIDATE_BUDGET", "20.5")]
    [InlineData("MATCHING_CANDIDATE_BUDGET", "")]
    public void MalformedEnv_Budget_FailsStartupValidation(string name, string value)
    {
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            [name] = value,
            ["MATCHING_RANKING_VERSION"] = null,
            ["MATCHING_RADIUS_METERS"] = null,
            ["MATCHING_FRESHNESS_SECONDS"] = null,
            ["MATCHING_REQUIRED_CAPABILITY"] = null,
            ["MATCHING_MAX_DISCOVERY_SCAN"] = null,
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.NotEmpty(policy.Validate());
        Assert.Throws<InvalidOperationException>(() => policy.ThrowIfInvalid());
    }

    [Theory]
    [InlineData("MATCHING_FRESHNESS_SECONDS", "abc")]
    [InlineData("MATCHING_FRESHNESS_SECONDS", "")]
    public void MalformedEnv_Freshness_FailsStartupValidation(string name, string value)
    {
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            [name] = value,
            ["MATCHING_RANKING_VERSION"] = null,
            ["MATCHING_RADIUS_METERS"] = null,
            ["MATCHING_CANDIDATE_BUDGET"] = null,
            ["MATCHING_REQUIRED_CAPABILITY"] = null,
            ["MATCHING_MAX_DISCOVERY_SCAN"] = null,
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.NotEmpty(policy.Validate());
        Assert.Throws<InvalidOperationException>(() => policy.ThrowIfInvalid());
    }

    [Theory]
    [InlineData("MATCHING_MAX_DISCOVERY_SCAN", "abc")]
    [InlineData("MATCHING_MAX_DISCOVERY_SCAN", "")]
    public void MalformedEnv_MaxDiscoveryScan_FailsStartupValidation(string name, string value)
    {
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            [name] = value,
            ["MATCHING_RANKING_VERSION"] = null,
            ["MATCHING_RADIUS_METERS"] = null,
            ["MATCHING_CANDIDATE_BUDGET"] = null,
            ["MATCHING_FRESHNESS_SECONDS"] = null,
            ["MATCHING_REQUIRED_CAPABILITY"] = null,
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.NotEmpty(policy.Validate());
        Assert.Throws<InvalidOperationException>(() => policy.ThrowIfInvalid());
    }

    [Fact]
    public void FromEnvironment_ValidExplicitValues_BindCorrectly()
    {
        using var _ = new ScopedEnv(new Dictionary<string, string?>
        {
            ["MATCHING_RANKING_VERSION"] = "v1",
            ["MATCHING_RADIUS_METERS"] = "1500",
            ["MATCHING_CANDIDATE_BUDGET"] = "33",
            ["MATCHING_FRESHNESS_SECONDS"] = "45",
            ["MATCHING_REQUIRED_CAPABILITY"] = " xl ",
            ["MATCHING_MAX_DISCOVERY_SCAN"] = "120",
        });
        var policy = MatchingPolicy.FromEnvironment();
        Assert.Empty(policy.Validate());
        Assert.Equal(1500, policy.RadiusMeters);
        Assert.Equal(33, policy.CandidateBudget);
        Assert.Equal(TimeSpan.FromSeconds(45), policy.FreshnessThreshold);
        Assert.Equal("xl", policy.RequiredCapability);
        Assert.Equal(120, policy.MaxDiscoveryScan);
    }

    [Fact]
    public void DefaultScan_BoundedAndAboveBudget()
    {
        Assert.InRange(MatchingPolicy.Default.MaxDiscoveryScan, MatchingPolicy.Default.CandidateBudget, 5000);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-5)]
    [InlineData(5001)]
    public void InvalidMaxDiscoveryScan_Fails(int scan)
    {
        var policy = MatchingPolicy.Default with { MaxDiscoveryScan = scan };
        Assert.NotEmpty(policy.Validate());
    }

    [Fact]
    public void MaxDiscoveryScan_BelowBudget_Fails()
    {
        var policy = MatchingPolicy.Default with { CandidateBudget = 20, MaxDiscoveryScan = 19 };
        Assert.NotEmpty(policy.Validate());
    }

    /// <summary>
    /// Test-only process-env scope: restores every touched variable on dispose so
    /// parallel test classes never observe leaked config.
    /// </summary>
    private sealed class ScopedEnv : IDisposable
    {
        private readonly Dictionary<string, string?> _original = new();

        public ScopedEnv(Dictionary<string, string?> values)
        {
            foreach (var (key, value) in values)
            {
                _original[key] = Environment.GetEnvironmentVariable(key);
                Environment.SetEnvironmentVariable(key, value);
            }
        }

        public void Dispose()
        {
            foreach (var (key, value) in _original)
                Environment.SetEnvironmentVariable(key, value);
        }
    }
}
