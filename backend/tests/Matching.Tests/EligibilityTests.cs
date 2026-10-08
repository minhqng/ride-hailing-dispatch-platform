using Matching.Domain;

namespace Matching.Tests;

// B-W05-02: eligibility precedes ranking. Fixed instants only — no sleeps, no wall clock.
public sealed class EligibilityTests
{
    private static readonly DateTime T0 = new(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc);
    private static readonly MatchingPolicy Policy = MatchingPolicy.Default with
    {
        FreshnessThreshold = TimeSpan.FromSeconds(60),
    };

    private static RawCandidate Raw(
        string? status = "AVAILABLE",
        int? version = 7,
        DateTime? capturedAt = null,
        string? capability = null) => new(
            "D1", 100, status, version, capturedAt ?? T0.AddSeconds(-10), capability);

    [Fact]
    public void AvailableFresh_Eligible()
    {
        Assert.Equal(EligibilityOutcome.Eligible, CandidateEligibility.Evaluate(Raw(), Policy, T0));
    }

    [Fact]
    public void ExactThreshold_Eligible()
    {
        // evaluatedAt - capturedAt == threshold is the canonical inclusive boundary.
        var raw = Raw(capturedAt: T0.AddSeconds(-60));
        Assert.Equal(EligibilityOutcome.Eligible, CandidateEligibility.Evaluate(raw, Policy, T0));
    }

    [Fact]
    public void JustStale_Excluded()
    {
        var raw = Raw(capturedAt: T0.AddSeconds(-61));
        Assert.Equal(EligibilityOutcome.StaleLocation, CandidateEligibility.Evaluate(raw, Policy, T0));
    }

    [Fact]
    public void FutureTimestamp_ExcludedFailClosed()
    {
        // No clock-skew subsystem: device-ahead samples cost efficiency only, never freshness trust.
        var raw = Raw(capturedAt: T0.AddSeconds(1));
        Assert.Equal(EligibilityOutcome.FutureLocation, CandidateEligibility.Evaluate(raw, Policy, T0));
    }

    [Theory]
    [InlineData("OFFLINE")]
    [InlineData("RESERVED")]
    [InlineData("ON_TRIP")]
    [InlineData("")]
    [InlineData(null)]
    public void NonAvailable_Excluded(string? status)
    {
        Assert.Equal(EligibilityOutcome.WrongStatus, CandidateEligibility.Evaluate(Raw(status: status), Policy, T0));
    }

    [Theory]
    [InlineData(null)]
    [InlineData(-1)]
    public void InvalidVersion_ExcludedNeverInvented(int? version)
    {
        Assert.Equal(EligibilityOutcome.InvalidVersion, CandidateEligibility.Evaluate(Raw(version: version), Policy, T0));
    }

    [Fact]
    public void MissingTimestamp_Excluded()
    {
        var raw = Raw() with { LocationCapturedAtUtc = null };
        Assert.Equal(EligibilityOutcome.InvalidCapturedAt, CandidateEligibility.Evaluate(raw, Policy, T0));
    }

    [Fact]
    public void CapabilityMismatch_ExcludedWhenRequired()
    {
        var policy = Policy with { RequiredCapability = "xl" };
        Assert.Equal(EligibilityOutcome.CapabilityMismatch, CandidateEligibility.Evaluate(Raw(), policy, T0));
        Assert.Equal(EligibilityOutcome.Eligible, CandidateEligibility.Evaluate(Raw(capability: "xl"), policy, T0));
    }

    [Fact]
    public void NoRequiredCapability_UnknownCapabilityPasses()
    {
        Assert.Equal(EligibilityOutcome.Eligible, CandidateEligibility.Evaluate(Raw(), Policy, T0));
    }
}
