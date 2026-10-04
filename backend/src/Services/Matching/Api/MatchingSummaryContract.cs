namespace Matching.Api;

/// <summary>
/// Fixture contract for Rider matching UX (B-W03-M01, B-W01-M01).
/// Render states only; never decides reservation/Trip truth.
/// </summary>
public sealed record MatchingSummaryContract(
    string TripId,
    int MatchingRound,
    string Stage,
    string Status);
