using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

public sealed record MatchingRecoveryDiagnostic(Guid TripId, int MatchingRound, int Stage,
    bool? Recovering, string RecoveryAuthority, bool? CurrentTripRound, bool LocallySuperseded);

public sealed record MatchingAttemptDiagnostic(int Ordinal, int StageNo, string Status, string Reconciliation);

public sealed record MatchingDetailedDiagnostic(Guid TripId, int MatchingRound, int Stage,
    string RoundStatus, bool CancelRequested, bool LocallySuperseded, bool UnknownOutcome,
    int CandidateAttempts, IReadOnlyList<MatchingAttemptDiagnostic> Attempts, string Authority);

/// <summary>
/// Local read only diagnostics. No Trip recovery/assignment authority is
/// inferred; the durable round/attempt ledger is the only source and Redis is
/// never consulted. B-W12-M01 exposes this as a debug view only.
/// </summary>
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

    public async Task<MatchingDetailedDiagnostic?> InspectDetailedAsync(Guid trip, int round,
        CancellationToken ct = default)
    {
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.RepeatableRead, ct);
        var row = await db.MatchingRounds.AsNoTracking().SingleOrDefaultAsync(r => r.TripId == trip && r.MatchingRound == round, ct);
        if (row is null) return null;
        var superseded = await db.MatchingRounds.AnyAsync(r => r.TripId == trip && r.MatchingRound > round, ct);
        var attempts = await db.MatchingAttempts.AsNoTracking()
            .Where(a => a.TripId == trip && a.MatchingRound == round)
            .OrderBy(a => a.Ordinal)
            .Select(a => new MatchingAttemptDiagnostic(a.Ordinal, a.StageNo, a.Status, ReconciliationFor(a.Status)))
            .ToListAsync(ct);
        return new(trip, round, row.CurrentStage, row.Status, row.CancelRequested, superseded,
            attempts.Any(a => a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown),
            attempts.Count, attempts, "matching-local-read-only");
    }

    private static string ReconciliationFor(string status) => status switch
    {
        MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown => "required",
        MatchingAttemptStatuses.Ready => "not-claimed",
        MatchingAttemptStatuses.Reserved => "conclusive-success",
        MatchingAttemptStatuses.Rejected => "conclusive-rejection",
        _ => "unknown-state"
    };
}
