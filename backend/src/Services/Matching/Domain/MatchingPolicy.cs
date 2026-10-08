using System.Globalization;

namespace Matching.Domain;

/// <summary>
/// Versioned server-side matching policy (B-W05-03).
///
/// Server configuration only: no request supplies radius, budget, threshold,
/// capability, scan bound, or weights (00 §4.5.4; 02 §14.5). <see cref="SupportedVersion"/>
/// ("v1") freezes the v1 semantics: eligibility-first filtering, then
/// distance-ascending + driverId-ordinal ranking, with the candidate cap
/// applied after ranking. New semantics arrive as new versions, never as
/// silent edits to v1.
///
/// <see cref="MaxDiscoveryScan"/> bounds discovery WORK (GEO rows materialized
/// and metadata reads per computation); <see cref="CandidateBudget"/> caps the
/// ranked RESULT. The scan bound is always greater than or equal to the budget.
/// </summary>
public sealed record MatchingPolicy(
    string RankingConfigVersion,
    double RadiusMeters,
    int CandidateBudget,
    TimeSpan FreshnessThreshold,
    string? RequiredCapability,
    int MaxDiscoveryScan)
{
    public const string SupportedVersion = "v1";

    /// <summary>Upper safety maximum for <see cref="MaxDiscoveryScan"/>.</summary>
    public const int MaxDiscoveryScanLimit = 5000;

    /// <summary>
    /// Course-scale defaults. Tunable, not product facts (00 §4.5.4);
    /// exact values are reproducible configuration, not ranking authority.
    /// </summary>
    public static MatchingPolicy Default => new(
        SupportedVersion,
        RadiusMeters: 2000,
        CandidateBudget: 20,
        FreshnessThreshold: TimeSpan.FromSeconds(60),
        RequiredCapability: null,
        MaxDiscoveryScan: 200);

    /// <summary>
    /// Builds policy from process environment with <see cref="Default"/>
    /// fallbacks for ABSENT variables. A PRESENT-but-malformed value is kept as
    /// an invalid sentinel that <see cref="Validate"/> rejects, so bad static
    /// config fails at startup via <see cref="ThrowIfInvalid"/> (fail fast,
    /// never per-request, never silent default).
    /// </summary>
    public static MatchingPolicy FromEnvironment() => new(
        Environment.GetEnvironmentVariable("MATCHING_RANKING_VERSION") ?? SupportedVersion,
        ParseDoubleStrict(Environment.GetEnvironmentVariable("MATCHING_RADIUS_METERS"), 2000),
        ParseIntStrict(Environment.GetEnvironmentVariable("MATCHING_CANDIDATE_BUDGET"), 20),
        ParseFreshnessStrict(Environment.GetEnvironmentVariable("MATCHING_FRESHNESS_SECONDS")),
        RequiredCapability: NormalizeCapability(Environment.GetEnvironmentVariable("MATCHING_REQUIRED_CAPABILITY")),
        MaxDiscoveryScan: ParseIntStrict(Environment.GetEnvironmentVariable("MATCHING_MAX_DISCOVERY_SCAN"), 200));

    /// <summary>Returns every static-policy defect; empty means valid.</summary>
    public IReadOnlyList<string> Validate()
    {
        var errors = new List<string>();
        if (!string.Equals(RankingConfigVersion, SupportedVersion, StringComparison.Ordinal))
            errors.Add($"unsupported rankingConfigVersion '{RankingConfigVersion}'; only '{SupportedVersion}' is supported.");
        if (double.IsNaN(RadiusMeters) || double.IsInfinity(RadiusMeters) || RadiusMeters <= 0 || RadiusMeters > 50000)
            errors.Add($"radiusMeters must be in (0, 50000]; was {RadiusMeters.ToString("R", CultureInfo.InvariantCulture)}.");
        if (CandidateBudget <= 0 || CandidateBudget > 1000)
            errors.Add($"candidateBudget must be in [1, 1000]; was {CandidateBudget}.");
        if (FreshnessThreshold <= TimeSpan.Zero || FreshnessThreshold > TimeSpan.FromHours(24))
            errors.Add($"freshnessThreshold must be in (0, 24h]; was {FreshnessThreshold}.");
        if (RequiredCapability is not null && (string.IsNullOrWhiteSpace(RequiredCapability) || RequiredCapability.Length > 64))
            errors.Add("requiredCapability must be null or a non-blank value of at most 64 characters.");
        if (MaxDiscoveryScan <= 0 || MaxDiscoveryScan > MaxDiscoveryScanLimit)
            errors.Add($"maxDiscoveryScan must be in [1, {MaxDiscoveryScanLimit}]; was {MaxDiscoveryScan}.");
        if (MaxDiscoveryScan > 0 && MaxDiscoveryScan < CandidateBudget)
            errors.Add($"maxDiscoveryScan ({MaxDiscoveryScan}) must be >= candidateBudget ({CandidateBudget}); the scan bound must cover the result cap.");
        return errors;
    }

    /// <summary>
    /// Throws on invalid static policy. Called once at host startup so bad
    /// configuration fails deployment, never random per-request calls.
    /// </summary>
    public void ThrowIfInvalid()
    {
        var errors = Validate();
        if (errors.Count > 0)
            throw new InvalidOperationException("Invalid Matching policy: " + string.Join("; ", errors));
    }

    private static double ParseDoubleStrict(string? raw, double fallback) =>
        raw is null
            ? fallback
            : double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out var v) ? v : double.NaN;

    private static int ParseIntStrict(string? raw, int fallback) =>
        raw is null
            ? fallback
            : int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var v) ? v : int.MinValue;

    private static TimeSpan ParseFreshnessStrict(string? raw)
    {
        if (raw is null)
            return TimeSpan.FromSeconds(60);
        if (double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out var seconds))
        {
            try
            {
                return TimeSpan.FromSeconds(seconds);
            }
            catch (Exception ex) when (ex is OverflowException or ArgumentException)
            {
                // Present but not representable as a TimeSpan: invalid sentinel for Validate.
                return TimeSpan.MinValue;
            }
        }

        return TimeSpan.MinValue;
    }

    private static string? NormalizeCapability(string? raw) =>
        string.IsNullOrWhiteSpace(raw) ? null : raw.Trim();
}
