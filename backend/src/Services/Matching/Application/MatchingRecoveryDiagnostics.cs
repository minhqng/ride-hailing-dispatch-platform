using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

public sealed record MatchingRecoveryDiagnostic(Guid TripId, int MatchingRound, int Stage,
    bool? Recovering, string RecoveryAuthority, bool? CurrentTripRound, bool LocallySuperseded);

/// <summary>Local read only diagnostics. No Trip recovery/assignment authority is inferred.</summary>
public sealed class MatchingRecoveryDiagnostics(DbContextOptions<MatchingDbContext> options)
{
    public async Task<MatchingRecoveryDiagnostic?> InspectAsync(Guid trip, int round, CancellationToken ct = default)
    {
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.RepeatableRead, ct);
        var row = await db.MatchingRounds.AsNoTracking().SingleOrDefaultAsync(r => r.TripId == trip && r.MatchingRound == round, ct);
        if (row is null) return null;
        var superseded = await db.MatchingRounds.AnyAsync(r => r.TripId == trip && r.MatchingRound > round, ct);
        return new(trip, round, row.CurrentStage, null, "trip-authority-unavailable", null, superseded);
    }
}
