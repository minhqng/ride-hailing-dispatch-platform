namespace Matching.Application;

// Constructor-only friend-test seam. No configuration, DI registration or request can enable it.
internal sealed class MatchingFaultpoints
{
    internal Func<ClaimedAttempt, CancellationToken, Task>? AfterCandidateReadBeforeReserve { get; init; }
    internal Func<ClaimedAttempt, CancellationToken, Task>? AfterReserveTimeoutBeforeReconcile { get; init; }
}
