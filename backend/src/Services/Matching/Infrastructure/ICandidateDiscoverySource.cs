namespace Matching.Infrastructure;

/// <summary>
/// Narrow discovery source consumed by the Slice-2 application service.
/// <see cref="CandidateDiscoveryAdapter"/> is the production implementation;
/// tests substitute deterministic stubs to orchestrate duplicate-create races
/// and to count discovery calls on replay. Returning
/// <see cref="DiscoveryOutcome"/> keeps the Slice-1 taxonomy
/// (Discovered / Incomplete / DependencyUnavailable) intact.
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
