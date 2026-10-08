namespace Matching.Domain;

/// <summary>
/// One advisory candidate as observed from the derived Redis projection
/// (B-W05-01/02). Evidence only: distance orders, version/capturedAt filter.
/// Carries no reservationId, ordinal, or attempt status (Slice 2).
///
/// <see cref="ObservedDriverVersion"/> is null when the projection member has
/// no parsable version; such candidates are excluded, never defaulted
/// (versions 0/1 must never be invented). <see cref="Capability"/> is null
/// when the projection carries none (W4 projection has no capability field).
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
/// Debug/domain-facing ranking explanation (B-W05-M03). Reconstructs why a
/// driver was tried, in order. No secrets, no raw Redis errors, no UI or
/// public-API commitment.
/// </summary>
public sealed record CandidateExplanation(
    string DriverId,
    int Rank,
    double DistanceMeters,
    int ObservedDriverVersion,
    DateTime LocationCapturedAtUtc);
