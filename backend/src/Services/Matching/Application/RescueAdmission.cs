using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

public sealed record ReplacementRoundRequest(ClaimedAttempt SupersededAttempt, int NewMatchingRound,
    Guid SourceOperationId, long TripAuthorityVersion);
public sealed record ExactReleaseObservation(ClaimedAttempt Identity, DateTime ReleasedAt);
public sealed record ReplacementRoundPermission(ReplacementRoundRequest Request, ExactReleaseObservation Cleanup);

public enum ReplacementAuthorityState { Granted, Denied, Unavailable }

/// <summary>
/// Tri-state answer from the trusted Trip port. Denial is a durable refusal;
/// Unavailable is a transport/dependency failure that must be retried, never
/// reported as a permanent rejection.
/// </summary>
public sealed record ReplacementAuthorityCheck(ReplacementAuthorityState State,
    ReplacementRoundPermission? Permission)
{
    public static ReplacementAuthorityCheck Grant(ReplacementRoundPermission permission) =>
        new(ReplacementAuthorityState.Granted, permission);
    public static ReplacementAuthorityCheck Denied { get; } =
        new(ReplacementAuthorityState.Denied, null);
    public static ReplacementAuthorityCheck Unavailable { get; } =
        new(ReplacementAuthorityState.Unavailable, null);
}

/// <summary>Trusted Trip port. A permission observation is not an atomic
/// cross-service fence; Matching's local admission remains the assignment gate.</summary>
public interface ITripReplacementAuthority
{
    Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct);
}

public enum ReplacementEvidenceState { Observed, Denied, Unavailable }

public sealed record ReplacementEvidenceCheck(ReplacementEvidenceState State,
    ExactReleaseObservation? Observation)
{
    public static ReplacementEvidenceCheck Observed(ExactReleaseObservation observation) =>
        new(ReplacementEvidenceState.Observed, observation);
    public static ReplacementEvidenceCheck Denied { get; } =
        new(ReplacementEvidenceState.Denied, null);
    public static ReplacementEvidenceCheck Unavailable { get; } =
        new(ReplacementEvidenceState.Unavailable, null);
}

public sealed class RescueCleanupObserver(IDriverReservationAuthority authority)
{
    /// <summary>Compatibility projection: conclusive evidence or nothing.</summary>
    public async Task<ExactReleaseObservation?> ObserveAsync(ClaimedAttempt old, CancellationToken ct = default) =>
        (await ObserveStateAsync(old, ct)).Observation;

    public async Task<ReplacementEvidenceCheck> ObserveStateAsync(ClaimedAttempt old, CancellationToken ct = default)
    {
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(TimeSpan.FromSeconds(5));
        try
        {
            var reply = await authority.QueryAsync(old, budget.Token).WaitAsync(budget.Token);
            return reply switch
            {
                ReservationQueryReply.HistoricallyReleased r when r.DriverId == old.DriverId &&
                    r.TripId == old.TripId && r.ReservationId == old.ReservationId &&
                    r.ReleasedAt != default => ReplacementEvidenceCheck.Observed(new(old, r.ReleasedAt)),
                ReservationQueryReply.DependencyUnavailable => ReplacementEvidenceCheck.Unavailable,
                _ => ReplacementEvidenceCheck.Denied,
            };
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { return ReplacementEvidenceCheck.Unavailable; }
        catch (TimeoutException) { return ReplacementEvidenceCheck.Unavailable; }
        catch (HttpRequestException) { return ReplacementEvidenceCheck.Unavailable; }
    }
}

internal static class RoundAdmission
{
    internal static async Task SerializeAsync(MatchingDbContext db, Guid trip, CancellationToken ct) =>
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({trip.ToString("D")}, 0))", ct);

    internal static Task<bool> HasOtherRoundAsync(MatchingDbContext db, Guid trip, int round, CancellationToken ct) =>
        db.MatchingRounds.AnyAsync(r => r.TripId == trip && r.MatchingRound != round, ct);
}

internal sealed class ReplacementAdmissionRequiredException : Exception;
