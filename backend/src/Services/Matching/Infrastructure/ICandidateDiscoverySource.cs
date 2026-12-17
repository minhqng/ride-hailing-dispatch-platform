namespace Matching.Infrastructure;

/// <summary>
/// Narrow discovery source consumed by the round service. <see cref="CandidateDiscoveryAdapter"/>
/// is the production implementation; tests substitute deterministic stubs. Returning
/// <see cref="DiscoveryOutcome"/> keeps the Discovered / Incomplete / DependencyUnavailable
/// taxonomy intact.
/// </summary>
public interface ICandidateDiscoverySource
{
    Task<DiscoveryOutcome> DiscoverAsync(
        double latitude,
        double longitude,
        Matching.Domain.MatchingPolicy policy,
        DateTime evaluatedAtUtc,
        CancellationToken ct = default);
}
