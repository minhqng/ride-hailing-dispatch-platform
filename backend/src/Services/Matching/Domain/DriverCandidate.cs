namespace Matching.Domain;

/// <summary>
/// One advisory candidate observed from the derived Redis projection. Distance orders;
/// version and capturedAt filter. Carries no reservationId, ordinal or attempt status.
///
/// <see cref="ObservedDriverVersion"/> is null when the projection has no parsable version; such
/// candidates are excluded, never defaulted. <see cref="Capability"/> is null when the
/// projection carries none.
/// </summary>
public sealed record DriverCandidate(
    string DriverId,
    double DistanceMeters,
    string DerivedStatus,
    int? ObservedDriverVersion,
    DateTime? LocationCapturedAtUtc,
    string? Capability);

/// <summary>
/// One GEO member exactly as discovered, before eligibility evaluation.
/// The adapter produces these; <see cref="MatchingComputation"/> filters,
/// ranks, and counts them. Members the adapter cannot parse at all never
/// become <see cref="RawCandidate"/> instances (counted as corrupt).
/// </summary>
public sealed record RawCandidate(
    string DriverId,
    double DistanceMeters,
    string? DerivedStatus,
    int? ObservedDriverVersion,
    DateTime? LocationCapturedAtUtc,
    string? Capability);

/// <summary>One ranked eligible candidate with its stable 0-based rank.</summary>
public sealed record RankedCandidate(DriverCandidate Candidate, int Rank);

/// <summary>
/// Ranking explanation: why a driver was tried, in order. No secrets or raw Redis errors.
/// </summary>
public sealed record CandidateExplanation(
    string DriverId,
    int Rank,
    double DistanceMeters,
    int ObservedDriverVersion,
    DateTime LocationCapturedAtUtc);
