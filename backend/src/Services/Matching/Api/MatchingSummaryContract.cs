namespace Matching.Api;

/// <summary>Render states for Rider matching UX; never decides reservation or Trip truth.</summary>
public sealed record MatchingSummaryContract(
    string TripId,
    int MatchingRound,
    string Stage,
    string Status);
