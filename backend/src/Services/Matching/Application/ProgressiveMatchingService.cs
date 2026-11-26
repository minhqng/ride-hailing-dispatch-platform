using RideHailing.Observability;
using System.Data;
using System.Diagnostics;
using System.Text.Json;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Matching.Application;

public sealed record MatchingProgress(Guid TripId, int MatchingRound, int StageNo, string Progress,
    long WorkflowVersion, string RoundStatus, bool CancelRequested, Guid? ResultIdentity,
    IReadOnlyList<MatchingStageRecord> Stages, IReadOnlyList<MatchingAttemptRecord> Attempts)
{
    // Progress is informational only; a winning reservation stays Driver-owned.
    // RESERVED reports Matching's conclusive stage outcome, never Trip truth.
    public MatchingProgressed? ToProgressed() => StageNo < 0 || RoundStatus == MatchingRoundStatuses.Cancelled ? null :
        new(TripId, MatchingRound, $"S{StageNo}", Progress, WorkflowVersion);
}
public sealed record MatchingProgressed(Guid TripId, int MatchingRound, string Stage, string Status, long WorkflowVersion);
public sealed record MatchingRecoveryKey(Guid TripId, int MatchingRound, int CurrentStage, long WorkflowVersion, bool CancelRequested);
// Keyset cursor for fair recovery scans: every pass resumes after the last
// row instead of re-reading the oldest fixed batch forever.
public sealed record MatchingScanCursor(Guid TripId, int MatchingRound);
public sealed record MatchingRecoveryPage(IReadOnlyList<MatchingRecoveryKey> Rounds, MatchingScanCursor? Next);
public sealed record StageOutcome(string Kind, MatchingProgress? State = null);
public sealed record MatchingFailed(Guid TripId, int MatchingRound, Guid ResultIdentity, long WorkflowVersion);

/// <summary>Explicit local operations. No locks survive discovery/permission I/O.
/// A caller resumes accepted inputs by inspecting the durable round, then invokes
/// the exact next stage or the existing attempt identity. No automatic scheduler.</summary>
public sealed class ProgressiveMatchingService(DbContextOptions<MatchingDbContext> options,
    ICandidateDiscoverySource discovery, ICandidateStartGate gate, TimeProvider clock,
    ILogger<ProgressiveMatchingService>? logger = null)
{
    private sealed record State(MatchingRoundRecord Round, MatchingInputRecord Input,
        List<MatchingAttemptRecord> Attempts, List<MatchingStageRecord> Stages);

    public async Task<IReadOnlyList<MatchingRecoveryKey>> ListRecoverableAsync(int limit, CancellationToken ct = default) =>
        (await ListRecoverablePageAsync(null, limit, ct)).Rounds;

    /// <summary>
    /// Stable keyset page over PROCESSING progressive rounds. The worker
    /// advances the cursor between polls, so a permanently waiting round can
    /// occupy at most one slot per scan instead of starving every newer round.
    /// Include cancelled rounds: uncertainty still needs exact reconciliation.
    /// </summary>
    public async Task<MatchingRecoveryPage> ListRecoverablePageAsync(MatchingScanCursor? after, int limit,
        CancellationToken ct = default)
    {
        if (limit is < 1 or > 100) throw new ArgumentOutOfRangeException(nameof(limit));
        await using var db = new MatchingDbContext(options);
        var query = after is null
            ? db.MatchingRounds.AsNoTracking().Where(r => r.Progressive && r.Status == MatchingRoundStatuses.Processing)
            : db.MatchingRounds.FromSqlInterpolated($"""
                SELECT * FROM matching_rounds
                WHERE progressive AND status = 'PROCESSING'
                  AND (trip_id, matching_round) > ({after.TripId}::uuid, {after.MatchingRound})
                """).AsNoTracking();
        var rows = await query.OrderBy(r => r.TripId).ThenBy(r => r.MatchingRound).Take(limit)
            .Select(r => new MatchingRecoveryKey(r.TripId, r.MatchingRound, r.CurrentStage, r.WorkflowRevision, r.CancelRequested))
            .ToListAsync(ct);
        var next = rows.Count == limit
            ? new MatchingScanCursor(rows[^1].TripId, rows[^1].MatchingRound)
            : null;
        return new(rows, next);
    }

    public async Task<MatchingProgress?> InspectAsync(Guid tripId, int round, CancellationToken ct = default)
    {
        var state = await ReadAsync(tripId, round, ct);
        return state is null ? null : View(state);
    }

    public async Task<StageOutcome> OpenStageAsync(Guid tripId, int round, int stageNo, CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("matching.stage.open"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("matchingRound", round);
        activity?.SetTag("stage", $"S{stageNo}");
        try
        {
            var outcome = await OpenStageCoreAsync(tripId, round, stageNo, ct);
            activity?.SetTag("stageOutcome", outcome.Kind);
            activity?.SetTag("resultingStage", outcome.State?.StageNo);
            SafeTelemetry.Try(() => logger?.LogInformation(
                "matching.stage.open {StageOutcome} tripId={TripId} matchingRound={MatchingRound} stage={Stage} candidateCount={CandidateCount}",
                outcome.Kind, tripId, round, stageNo, outcome.State?.Stages.LastOrDefault(s => s.StageNo == stageNo)?.CandidateCount));
            return outcome;
        }
        catch
        {
            activity?.SetStatus(ActivityStatusCode.Error, "stage-open-fault");
            throw;
        }
    }

    private async Task<StageOutcome> OpenStageCoreAsync(Guid tripId, int round, int stageNo, CancellationToken ct)
    {
        if (tripId == Guid.Empty || round < 0 || stageNo is < 0 or > 2) return new("INVALID");
        var before = await ReadAsync(tripId, round, ct);
        if (before is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
        if (stageNo <= before.Round.CurrentStage) return new("REPLAY", View(before));
        if (stageNo != before.Round.CurrentStage + 1) return new("STAGE_ORDER", View(before));
        if (!CanAdvance(before)) return new("FENCED", View(before));

        if (!await PermittedAsync(tripId, round, ct)) return new("PERMISSION_UNCONFIRMED", View(before));
        var bundle = JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(before.Input.PolicyJson)
            ?? throw new InvalidOperationException("No frozen policy.");
        bundle.ThrowIfInvalid();
        var policy = bundle.Stage(stageNo);
        var now = clock.GetUtcNow().UtcDateTime;
        // PostgreSQL timestamps retain microseconds. Freeze that same instant
        // in JSON and relational evidence before evaluating freshness.
        now = new DateTime(now.Ticks - now.Ticks % 10, DateTimeKind.Utc);
        var found = await discovery.DiscoverAsync(before.Input.PickupLatitude, before.Input.PickupLongitude, policy, now, ct);
        if (found is not DiscoveryOutcome.Discovered complete)
            return new(found is DiscoveryOutcome.Incomplete ? "DISCOVERY_INCOMPLETE" : "DISCOVERY_UNAVAILABLE", View(before));
        // Exclude ALL previously admitted identities before ranking applies its cap.
        var excluded = before.Attempts.Select(a => a.DriverId).ToHashSet(StringComparer.Ordinal);
        var candidates = complete.Candidates.Where(c => !excluded.Contains(c.DriverId)).ToList();
        var computation = MatchingComputation.Compute(candidates, complete.CorruptExcluded, policy, now);
        var start = before.Attempts.Count;
        var snapshot = MatchingRoundSnapshot.Create(tripId, round, policy, now, computation.Ranked);
        snapshot = snapshot with { Candidates = snapshot.Candidates.Select(c => c with { Ordinal = start + c.Ordinal }).ToList() };

        await using (var db = new MatchingDbContext(options))
        await using (var tx = await db.Database.BeginTransactionAsync(ct))
        {
            await RoundAdmission.SerializeAsync(db, tripId, ct);
            await MatchingAttemptClaimService.LockRoundAsync(db, tripId, round, ct);
            var current = await LoadAsync(db, tripId, round, ct);
            if (current is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
            if (stageNo <= current.Round.CurrentStage) return new("REPLAY", View(current));
            if (await db.MatchingRounds.AnyAsync(r => r.TripId == tripId && r.MatchingRound > round, ct))
                return new("SUPERSEDED", View(current));
            if (current.Round.WorkflowRevision != before.Round.WorkflowRevision || !CanAdvance(current))
                return new("STALE_OR_FENCED", View(current));
            current.Round.OpenStage(stageNo, now);
            if (stageNo > 0)
            {
                current.Stages[^1].Status = "EXHAUSTED";
                current.Stages[^1].UpdatedAt = now;
                MatchingProgressOutbox.Enqueue(db, tripId, round, stageNo - 1, "EXHAUSTED",
                    current.Round.WorkflowRevision, now, current.Input.CorrelationId,
                    current.Input.MessageId.ToString("D"));
                current.Round.BumpWorkflowRevision(now);
            }
            MatchingProgressOutbox.Enqueue(db, tripId, round, stageNo, "OPEN",
                current.Round.WorkflowRevision, now, current.Input.CorrelationId,
                current.Input.MessageId.ToString("D"));
            db.MatchingStages.Add(new MatchingStageRecord
            {
                TripId = tripId, MatchingRound = round, StageNo = stageNo, StartOrdinal = start,
                CandidateCount = snapshot.Candidates.Count, PolicyJson = JsonSerializer.Serialize(policy),
                SnapshotJson = JsonSerializer.Serialize(snapshot), EvaluatedAt = now, UpdatedAt = now,
                OpenedRevision = current.Round.WorkflowRevision
            });
            foreach (var candidate in snapshot.Candidates)
            {
                var attempt = MatchingAttemptRecord.Create(tripId, round, candidate.Ordinal, candidate.DriverId,
                    Guid.NewGuid(), candidate.ObservedDriverVersion, now);
                attempt.OwnStage(stageNo);
                db.MatchingAttempts.Add(attempt);
            }
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
        }
        // Recorded only after the stage transaction committed: a fenced or
        // failed opening never fabricates candidate counts.
        foreach (var candidate in snapshot.Candidates)
            SafeTelemetry.Try(() => Activity.Current?.AddEvent(new ActivityEvent("matching.candidate",
                tags: new ActivityTagsCollection
                {
                    { "stage", $"S{stageNo}" }, { "candidateRank", candidate.Ordinal },
                    { "candidateDistance", candidate.DistanceMeters },
                    { "candidateAge", (snapshot.EvaluatedAtUtc - candidate.LocationCapturedAtUtc).TotalSeconds }
                })));
        SafeTelemetry.Try(() => Activity.Current?.SetTag("candidateCount", snapshot.Candidates.Count));
        SafeTelemetry.Try(() => Activity.Current?.SetTag("discoveredCount", complete.Candidates.Count));
        SafeTelemetry.Try(() => Activity.Current?.SetTag("previouslyAttempted", excluded.Count));
        SafeTelemetry.Try(() => Activity.Current?.SetTag("staleExcluded", computation.Counters.StaleExcluded));
        SafeTelemetry.Try(() => MatchingTelemetry.CandidateCount.Record(snapshot.Candidates.Count,
            new KeyValuePair<string, object?>("stage", $"S{stageNo}")));
        if (computation.Counters.StaleExcluded > 0)
            SafeTelemetry.Try(() => MatchingTelemetry.StaleCandidates.Add(computation.Counters.StaleExcluded,
                new KeyValuePair<string, object?>("stage", $"S{stageNo}")));
        return new("OPENED", await InspectAsync(tripId, round, ct));
    }

    public async Task<StageOutcome> CompleteNoDriverAsync(Guid tripId, int round, long expectedRevision, CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("matching.no_driver"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("matchingRound", round);
        activity?.SetTag("stage", "S2");
        try
        {
            var outcome = await CompleteNoDriverCoreAsync(tripId, round, expectedRevision, ct);
            activity?.SetTag("noDriverResult", outcome.Kind);
            SafeTelemetry.Try(() => logger?.LogInformation(
                "matching.no_driver {NoDriverResult} tripId={TripId} matchingRound={MatchingRound}",
                outcome.Kind, tripId, round));
            return outcome;
        }
        catch
        {
            activity?.SetStatus(ActivityStatusCode.Error, "no-driver-fault");
            throw;
        }
    }

    private async Task<StageOutcome> CompleteNoDriverCoreAsync(Guid tripId, int round, long expectedRevision, CancellationToken ct)
    {
        var before = await ReadAsync(tripId, round, ct);
        if (before is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
        if (before.Round.Status == MatchingRoundStatuses.NoDriver) return new("REPLAY", View(before));
        if (before.Round.CurrentStage != 2 || !CanAdvance(before)) return new("FENCED", View(before));
        if (!await PermittedAsync(tripId, round, ct)) return new("PERMISSION_UNCONFIRMED", View(before));
        await using (var db = new MatchingDbContext(options))
        await using (var tx = await db.Database.BeginTransactionAsync(ct))
        {
            await RoundAdmission.SerializeAsync(db, tripId, ct);
            await MatchingAttemptClaimService.LockRoundAsync(db, tripId, round, ct);
            var state = await LoadAsync(db, tripId, round, ct);
            if (state is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
            if (state.Round.Status == MatchingRoundStatuses.NoDriver) return new("REPLAY", View(state));
            if (await db.MatchingRounds.AnyAsync(r => r.TripId == tripId && r.MatchingRound > round, ct))
                return new("SUPERSEDED", View(state));
            if (state.Round.WorkflowRevision != expectedRevision || state.Round.CurrentStage != 2 || !CanAdvance(state))
                return new("STALE_OR_FENCED", View(state));
            var now = clock.GetUtcNow().UtcDateTime;
            var resultId = Guid.NewGuid();
            state.Round.CompleteWithoutDriver(resultId, now);
            state.Stages[^1].Status = "EXHAUSTED";
            state.Stages[^1].UpdatedAt = now;
            MatchingProgressOutbox.Enqueue(db, tripId, round, 2, "EXHAUSTED",
                state.Round.WorkflowRevision, now, state.Input.CorrelationId,
                state.Input.MessageId.ToString("D"));
            var envelope = new MessageEnvelopeV1<MatchingFailed>(resultId, "MatchingFailed", 1, now,
                state.Input.CorrelationId, state.Input.MessageId.ToString("D"), tripId.ToString("D"),
                state.Round.WorkflowRevision, new(tripId, round, resultId, state.Round.WorkflowRevision));
            db.MatchingOutbox.Add(new MatchingOutboxRecord
            {
                MessageId = resultId, TripId = tripId, MatchingRound = round, MessageType = "MatchingFailed",
                EnvelopeJson = JsonSerializer.Serialize(envelope), CreatedAt = now
            });
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
        }
        SafeTelemetry.Try(() => MatchingTelemetry.NoDriver.Add(1, new KeyValuePair<string, object?>("stage", "S2")));
        return new("NO_DRIVER", await InspectAsync(tripId, round, ct));
    }

    /// <summary>Trusted application seam for Trip-origin cancellation evidence.
    /// It supplies no permission and is not exposed over unauthenticated HTTP.
    /// Reconciliation of exact existing reservations remains available.</summary>
    public async Task<StageOutcome> ObserveCancellationAsync(Guid tripId, int round, long sourceVersion, CancellationToken ct = default)
    {
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        await MatchingAttemptClaimService.LockRoundAsync(db, tripId, round, ct);
        var state = await LoadAsync(db, tripId, round, ct);
        if (state is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
        if (sourceVersion <= state.Input.SourceVersion) return new("STALE_SOURCE_VERSION", View(state));
        state.Round.ObserveCancellation(sourceVersion, clock.GetUtcNow().UtcDateTime);
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return new("CANCELLATION_OBSERVED", View(state));
    }

    /// <summary>
    /// Consumes Trip-authored cancellation evidence. The flag is durable even
    /// when an IN_FLIGHT/UNKNOWN attempt still owns reconciliation; only a
    /// round with no remote uncertainty becomes terminal immediately.
    /// </summary>
    public async Task<StageOutcome> CancelFromTripAsync(Guid tripId, int round, long sourceVersion,
        CancellationToken ct = default, Guid? messageId = null, string reason = "trip-cancelled")
    {
        if (tripId == Guid.Empty || round < 0 || sourceVersion < 1) return new("INVALID");
        if (string.IsNullOrWhiteSpace(reason) || reason.Length > 128) return new("INVALID");
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        // Intake takes the same per-Trip advisory lock before committing a new
        // round. A cancellation that arrives first therefore leaves a durable
        // tombstone intake must observe, and one that arrives after a committed
        // round sees that round. No global ordering is assumed.
        await RoundAdmission.SerializeAsync(db, tripId, ct);
        // A concurrent intake may have inserted the round but not committed.
        // A plain read does not wait on that insert; taking FOR UPDATE here
        // while holding the advisory lock would deadlock against intake's
        // later lock acquisition. Only lock a visible (committed) row.
        if (await db.MatchingRounds.AsNoTracking().AnyAsync(x =>
                x.TripId == tripId && x.MatchingRound == round, ct))
            await MatchingAttemptClaimService.LockRoundAsync(db, tripId, round, ct);
        var state = await LoadAsync(db, tripId, round, ct);
        var now = clock.GetUtcNow().UtcDateTime;
        if (state is null)
        {
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO matching_cancellations
                    (trip_id, matching_round, source_version, reason, message_id, received_at)
                VALUES ({tripId}, {round}, {sourceVersion}, {reason}, {messageId ?? Guid.NewGuid()}, {now})
                ON CONFLICT (trip_id, matching_round) DO UPDATE
                SET source_version = GREATEST(matching_cancellations.source_version, EXCLUDED.source_version),
                    reason = CASE WHEN EXCLUDED.source_version >= matching_cancellations.source_version
                        THEN EXCLUDED.reason ELSE matching_cancellations.reason END,
                    message_id = CASE WHEN EXCLUDED.source_version >= matching_cancellations.source_version
                        THEN EXCLUDED.message_id ELSE matching_cancellations.message_id END,
                    received_at = CASE WHEN EXCLUDED.source_version >= matching_cancellations.source_version
                        THEN EXCLUDED.received_at ELSE matching_cancellations.received_at END
                """, ct);
            await tx.CommitAsync(ct);
            return new("DEFERRED");
        }
        if (state.Round.Status != MatchingRoundStatuses.Processing) return new("TERMINAL", View(state));
        if (sourceVersion <= state.Input.SourceVersion) return new("STALE_SOURCE_VERSION", View(state));

        state.Round.ObserveCancellation(sourceVersion, now);
        var active = state.Attempts.Any(a => a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown);
        if (!active) state.Round.Cancel(now);
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return new(active ? "AWAITING_RECONCILIATION" : "CANCELLED", View(state));
    }

    /// <summary>
    /// Bounded restart-safe follow-up: once reconciliation has removed the
    /// last remote uncertainty, a cancellation-requested round terminalizes
    /// and leaves the recovery scan.
    /// </summary>
    public async Task<StageOutcome> FinalizeCancellationAsync(Guid tripId, int round,
        CancellationToken ct = default)
    {
        if (tripId == Guid.Empty || round < 0) return new("INVALID");
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        await RoundAdmission.SerializeAsync(db, tripId, ct);
        await MatchingAttemptClaimService.LockRoundAsync(db, tripId, round, ct);
        var state = await LoadAsync(db, tripId, round, ct);
        if (state is null) return new("INPUT_NOT_FOUND_OR_LEGACY");
        if (state.Round.Status != MatchingRoundStatuses.Processing) return new("TERMINAL", View(state));
        if (!state.Round.CancelRequested) return new("NOT_CANCELLED", View(state));
        if (state.Attempts.Any(a => a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown))
            return new("AWAITING_RECONCILIATION", View(state));

        state.Round.Cancel(clock.GetUtcNow().UtcDateTime);
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return new("CANCELLED", View(state));
    }

    private async Task<bool> PermittedAsync(Guid trip, int round, CancellationToken ct)
    {
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(TimeSpan.FromSeconds(5));
        try { return await gate.CheckAsync(trip, round, budget.Token).WaitAsync(budget.Token) == CandidateStartVerdict.Permitted; }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { return false; }
        catch (TimeoutException) { return false; }
        catch (HttpRequestException) { return false; }
    }

    private static bool CanAdvance(State s) => s.Round.Status == MatchingRoundStatuses.Processing && !s.Round.CancelRequested &&
        s.Attempts.All(a => a.Status == MatchingAttemptStatuses.Rejected);

    private async Task<State?> ReadAsync(Guid trip, int round, CancellationToken ct)
    {
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.RepeatableRead, ct);
        var state = await LoadAsync(db, trip, round, ct);
        await tx.CommitAsync(ct);
        return state;
    }

    private static async Task<State?> LoadAsync(MatchingDbContext db, Guid trip, int round, CancellationToken ct)
    {
        var record = await db.MatchingRounds.SingleOrDefaultAsync(x => x.TripId == trip && x.MatchingRound == round, ct);
        if (record is null || !record.Progressive) return null;
        var input = await db.MatchingInputs.AsNoTracking().SingleAsync(x => x.TripId == trip && x.MatchingRound == round, ct);
        var attempts = await db.MatchingAttempts.AsNoTracking().Where(x => x.TripId == trip && x.MatchingRound == round)
            .OrderBy(x => x.Ordinal).ToListAsync(ct);
        await ProgressiveLedgerValidator.ValidateAsync(db, record, attempts, ct);
        var stages = await db.MatchingStages.Where(x => x.TripId == trip && x.MatchingRound == round).OrderBy(x => x.StageNo).ToListAsync(ct);
        return new(record, input, attempts, stages);
    }

    private static MatchingProgress View(State s) => new(s.Round.TripId, s.Round.MatchingRound, s.Round.CurrentStage,
        s.Attempts.Any(a => a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown) ? "UNKNOWN" :
        s.Round.CurrentStage < 0 ? "ACCEPTED" : s.Stages[^1].Status,
        s.Round.WorkflowRevision, s.Round.Status, s.Round.CancelRequested, s.Round.ResultIdentity, s.Stages, s.Attempts);
}
