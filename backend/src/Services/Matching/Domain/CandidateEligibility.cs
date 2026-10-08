namespace Matching.Domain;

/// <summary>
/// Eligibility verdict for one candidate (B-W05-02). Ranking may only score
/// <see cref="Eligible"/> candidates (01 §7.1; RHI-016).
/// </summary>
public enum EligibilityOutcome
{
    Eligible,
    WrongStatus,
    StaleLocation,
    FutureLocation,
    InvalidCapturedAt,
    InvalidVersion,
    CapabilityMismatch,
}

/// <summary>
/// Pure eligibility predicates (B-W05-02). Filter BEFORE ranking; a high
/// score can never make an ineligible driver reservable.
///
/// Fail-closed rules: missing/invalid version is excluded (versions are never
/// invented); a location timestamp after <paramref name="evaluatedAtUtc"/>
/// is excluded (no clock-skew subsystem exists — a device-ahead sample costs
/// efficiency only, never freshness trust); unknown capability fails against
/// a required capability.
/// </summary>
public static class CandidateEligibility
{
    public const string AvailableStatus = "AVAILABLE";

    public static EligibilityOutcome Evaluate(
        RawCandidate candidate,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc)
    {
        if (!string.Equals(candidate.DerivedStatus, AvailableStatus, StringComparison.Ordinal))
            return EligibilityOutcome.WrongStatus;

        if (candidate.ObservedDriverVersion is not { } version || version < 0)
            return EligibilityOutcome.InvalidVersion;

        if (candidate.LocationCapturedAtUtc is not { } capturedAt)
            return EligibilityOutcome.InvalidCapturedAt;

        if (capturedAt > evaluatedAtUtc)
            return EligibilityOutcome.FutureLocation;

        if (evaluatedAtUtc - capturedAt > policy.FreshnessThreshold)
            return EligibilityOutcome.StaleLocation;

        if (policy.RequiredCapability is not null &&
            !string.Equals(candidate.Capability, policy.RequiredCapability, StringComparison.Ordinal))
            return EligibilityOutcome.CapabilityMismatch;

        return EligibilityOutcome.Eligible;
    }

    public static DriverCandidate ToCandidate(RawCandidate raw) => new(
        raw.DriverId,
        raw.DistanceMeters,
        raw.DerivedStatus ?? string.Empty,
        raw.ObservedDriverVersion,
        raw.LocationCapturedAtUtc,
        raw.Capability);
}
