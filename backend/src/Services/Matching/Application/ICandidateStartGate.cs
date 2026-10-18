namespace Matching.Application;

public enum CandidateStartVerdict { Permitted, NotPermitted, Unknown }

/// <summary>Trip-owned cancellation/current-epoch permission. A future adapter must
/// obtain authoritative permission for this exact round, never read Trip's database.
/// A permission observation cannot eliminate a subsequent cancellation race:
/// Trip still owns fencing late results and executing exact cleanup.</summary>
public interface ICandidateStartGate
{
    Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct);
}
