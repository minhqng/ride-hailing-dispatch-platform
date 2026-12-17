namespace Matching.Domain;

/// <summary>
/// Eligibility verdict for one candidate. Ranking only scores <see cref="Eligible"/>
/// candidates.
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
/// Pure eligibility predicates. Filter before ranking; a high score never makes an ineligible
/// driver reservable.
///
/// Fail-closed: a missing/invalid version is excluded (never invented); a location timestamp
/// after <paramref name="evaluatedAtUtc"/> is excluded; unknown capability fails against a
/// required capability.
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
