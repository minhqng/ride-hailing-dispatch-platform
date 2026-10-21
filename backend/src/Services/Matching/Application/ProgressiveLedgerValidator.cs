using System.Text.Json;
using Matching.Domain;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

internal static class ProgressiveLedgerValidator
{
    internal static async Task ValidateAsync(MatchingDbContext db, MatchingRoundRecord round,
        IReadOnlyList<MatchingAttemptRecord> attempts, CancellationToken ct)
    {
        var stages = await db.MatchingStages.AsNoTracking().Where(s => s.TripId == round.TripId && s.MatchingRound == round.MatchingRound)
            .OrderBy(s => s.StageNo).ToListAsync(ct);
        if (stages.Count != round.CurrentStage + 1) throw new InvalidOperationException("Stage ledger is not dense.");
        var input = await db.MatchingInputs.AsNoTracking().SingleAsync(x => x.TripId == round.TripId && x.MatchingRound == round.MatchingRound, ct);
        var bundle = JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(input.PolicyJson)
            ?? throw new InvalidOperationException("Missing frozen policy.");
        bundle.ThrowIfInvalid();
        int start = 0;
        for (var n = 0; n < stages.Count; n++)
        {
            var stage = stages[n];
            var policy = JsonSerializer.Deserialize<MatchingPolicy>(stage.PolicyJson);
            var snapshot = JsonSerializer.Deserialize<MatchingRoundSnapshot>(stage.SnapshotJson)
                ?? throw new InvalidOperationException("Missing stage snapshot.");
            var expectedStatus = n < round.CurrentStage ? "EXHAUSTED" : round.Status switch
            {
                MatchingRoundStatuses.Reserved => "RESERVED",
                MatchingRoundStatuses.NoDriver => "EXHAUSTED",
                _ => "OPEN"
            };
            if (stage.StageNo != n || stage.StartOrdinal != start || stage.CandidateCount != snapshot.Candidates.Count ||
                policy != bundle.Stage(n) || snapshot.TripId != round.TripId || snapshot.MatchingRound != round.MatchingRound ||
                snapshot.EvaluatedAtUtc != stage.EvaluatedAt || snapshot.RankingConfigVersion != policy.RankingConfigVersion ||
                snapshot.RadiusMeters != policy.RadiusMeters || snapshot.CandidateBudget != policy.CandidateBudget ||
                snapshot.FreshnessThresholdSeconds != policy.FreshnessThreshold.TotalSeconds || snapshot.RequiredCapability != policy.RequiredCapability ||
                stage.CandidateCount > policy.CandidateBudget || stage.OpenedRevision > round.WorkflowRevision ||
                stage.Status != expectedStatus)
                throw new InvalidOperationException("Stage snapshot/policy interval is contradictory.");
            foreach (var candidate in snapshot.Candidates)
            {
                if (start >= attempts.Count) throw new InvalidOperationException("Stage interval exceeds ledger.");
                var a = attempts[start];
                if (a.Ordinal != start || candidate.Ordinal != start || a.StageNo != n ||
                    a.DriverId != candidate.DriverId || a.ObservedDriverVersion != candidate.ObservedDriverVersion ||
                    (n < round.CurrentStage && a.Status != MatchingAttemptStatuses.Rejected))
                    throw new InvalidOperationException("Stage snapshot differs from its exact global-ordinal interval.");
                start++;
            }
        }
        if (start != attempts.Count || attempts.Select(a => a.DriverId).Distinct(StringComparer.Ordinal).Count() != attempts.Count)
            throw new InvalidOperationException("Stage intervals do not cover the unique-driver ledger.");
        var winners = attempts.Where(a => a.Status == MatchingAttemptStatuses.Reserved).ToList();
        if ((round.Status == MatchingRoundStatuses.Processing && winners.Count != 0) ||
            (round.Status == MatchingRoundStatuses.NoDriver && attempts.Any(a => a.Status != MatchingAttemptStatuses.Rejected)) ||
            (round.Status == MatchingRoundStatuses.Reserved && (winners.Count != 1 ||
                winners[0].ReservationId != round.WinningReservationId || winners[0].DriverId != round.SelectedDriverId)))
            throw new InvalidOperationException("Round result contradicts the authoritative attempt ledger.");
    }
}
