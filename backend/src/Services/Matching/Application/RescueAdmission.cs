using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

public sealed record ReplacementRoundRequest(ClaimedAttempt SupersededAttempt, int NewMatchingRound,
    Guid SourceOperationId, long TripAuthorityVersion);
public sealed record ExactReleaseObservation(ClaimedAttempt Identity, DateTime ReleasedAt);
public sealed record ReplacementRoundPermission(ReplacementRoundRequest Request, ExactReleaseObservation Cleanup);

/// <summary>Proposed trusted Trip port, not an approved production adapter. A permission
/// observation is not an atomic cross-service fence. Production replacement stays disabled.</summary>
public interface ITripReplacementAuthority
{
    Task<ReplacementRoundPermission?> CheckAsync(ReplacementRoundRequest request, CancellationToken ct);
}

public sealed class RescueCleanupObserver(IDriverReservationAuthority authority)
{
    public async Task<ExactReleaseObservation?> ObserveAsync(ClaimedAttempt old, CancellationToken ct = default)
    {
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(TimeSpan.FromSeconds(5));
        try
        {
            var reply = await authority.QueryAsync(old, budget.Token).WaitAsync(budget.Token);
            return reply is ReservationQueryReply.HistoricallyReleased r && r.DriverId == old.DriverId &&
                r.TripId == old.TripId && r.ReservationId == old.ReservationId && r.ReleasedAt != default
                ? new(old, r.ReleasedAt) : null;
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { return null; }
        catch (TimeoutException) { return null; }
        catch (HttpRequestException) { return null; }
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
