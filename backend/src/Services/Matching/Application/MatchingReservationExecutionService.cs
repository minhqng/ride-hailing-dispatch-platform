using RideHailing.Observability;
using System.Data;
using System.Diagnostics;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Matching.Application;

/// <summary>Bounded, explicitly invoked local workflow; no worker or HTTP entrypoint.
/// Every database scope ends before authority/gate I/O. Only the fresh claim winner
/// starts a command; recovery queries an existing identity and may retry it once.</summary>
public sealed class MatchingReservationExecutionService(
    DbContextOptions<MatchingDbContext> options,
    MatchingAttemptClaimService claims,
    IDriverReservationAuthority authority,
    ICandidateStartGate gate,
    TimeProvider clock,
    ILogger<MatchingReservationExecutionService>? logger = null)
{
    private static readonly TimeSpan AuthorityBudget = TimeSpan.FromSeconds(5);
    private readonly MatchingFaultpoints? faultpoints;

    internal MatchingReservationExecutionService(DbContextOptions<MatchingDbContext> options,
        MatchingAttemptClaimService claims, IDriverReservationAuthority authority, ICandidateStartGate gate,
        TimeProvider clock, MatchingFaultpoints faultpoints) : this(options, claims, authority, gate, clock)
    { this.faultpoints = faultpoints; }

    public async Task<AttemptExecutionOutcome> StartAsync(Guid tripId, int round, int ordinal, CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("matching.attempt"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("matchingRound", round);
        activity?.SetTag("candidateRank", ordinal);
        try
        {
            var outcome = await WithLocalFailureSemanticsAsync(
                () => StartCoreAsync(tripId, round, ordinal, ct), ct);
            SafeTelemetry.Try(() => Observe(activity, outcome));
            SafeTelemetry.Try(() => logger?.LogInformation(
                "matching.attempt {ReserveResult} tripId={TripId} matchingRound={MatchingRound} candidateRank={CandidateRank} " +
                "driverId={DriverId} reservationId={ReservationId} unknownOutcome={UnknownOutcome}",
                MatchingTelemetry.ExecutionToken(outcome.Kind), tripId, round, ordinal,
                outcome.Identity?.DriverId, outcome.Identity?.ReservationId, outcome.Kind is AttemptExecutionKind.Unresolved or AttemptExecutionKind.DependencyUnavailable));
            return outcome;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            activity?.SetTag("reserveResult", "fault");
            activity?.SetTag("unknownOutcome", true);
            throw;
        }
    }

    private static void Observe(Activity? activity, AttemptExecutionOutcome outcome)
    {
        activity?.SetTag("reserveResult", MatchingTelemetry.ExecutionToken(outcome.Kind));
        activity?.SetTag("unknownOutcome", outcome.Kind is AttemptExecutionKind.Unresolved or AttemptExecutionKind.DependencyUnavailable);
        activity?.SetTag("durableStatus", outcome.DurableStatus);
        activity?.SetTag("driverId", outcome.Identity?.DriverId);
        activity?.SetTag("reservationId", outcome.Identity?.ReservationId);
    }

    private async Task<AttemptExecutionOutcome> StartCoreAsync(Guid tripId, int round, int ordinal, CancellationToken ct)
    {
        if (tripId == Guid.Empty || round < 0 || ordinal < 0)
            return new(AttemptExecutionKind.ValidationFailure, "invalid-attempt-key");

        // Permission is never inferred from a Matching-local row. This is not a
        // distributed cancellation lock; late ownership still requires Trip cleanup.
        using var permissionBudget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        permissionBudget.CancelAfter(AuthorityBudget);
        CandidateStartVerdict permission;
        try
        {
            permission = await gate.CheckAsync(tripId, round, permissionBudget.Token).WaitAsync(permissionBudget.Token);
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            return new(AttemptExecutionKind.NotPermitted, "candidate-start-permission-timeout");
        }
        catch (TimeoutException)
        {
            return new(AttemptExecutionKind.NotPermitted, "candidate-start-permission-timeout");
        }
        catch (HttpRequestException)
        {
            return new(AttemptExecutionKind.NotPermitted, "candidate-start-permission-unavailable");
        }
        if (permission != CandidateStartVerdict.Permitted)
            return new(AttemptExecutionKind.NotPermitted, "candidate-start:" + permission);

        var claim = await claims.TryClaimAsync(tripId, round, ordinal, ct);
        if (claim is not MatchingAttemptClaimOutcome.Claimed won)
            return new(claim is MatchingAttemptClaimOutcome.DependencyUnavailable
                ? AttemptExecutionKind.DependencyUnavailable : AttemptExecutionKind.LocalState, claim.GetType().Name);

        var snapshot = await InspectAsync(won.Attempt, ct);
        if (snapshot is null)
            return new(AttemptExecutionKind.InvariantError, "claimed-attempt-missing", won.Attempt);
        if (snapshot.Status != MatchingAttemptStatuses.InFlight)
            return new(AttemptExecutionKind.StaleObservation, "claim-state-changed", won.Attempt, snapshot.Status);
        if (faultpoints?.AfterCandidateReadBeforeReserve is { } afterRead)
            await afterRead(won.Attempt, ct);
        if (!await CurrentPermissionAsync(won.Attempt, ct))
            return new(AttemptExecutionKind.NotPermitted, "candidate-start-permission-revoked", won.Attempt);
        var current = await InspectAsync(won.Attempt, ct);
        if (current != snapshot || snapshot.CancelRequested || snapshot.StageNo != snapshot.CurrentStage && snapshot.CurrentStage >= 0)
            return new(AttemptExecutionKind.StaleObservation, "claim-state-changed-before-reserve", won.Attempt);
        await using (var db = new MatchingDbContext(options))
            if (await db.MatchingRounds.AnyAsync(r => r.TripId == tripId && r.MatchingRound > round, ct))
                return new(AttemptExecutionKind.NotPermitted, "round-superseded", won.Attempt);
        return await InteractAsync(snapshot, queryFirst: false, retryNotObserved: false, ct);
    }

    public async Task<AttemptExecutionOutcome> ReconcileAsync(Guid tripId, int round, int ordinal,
        bool retryNotObserved = false, CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("matching.reconcile"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("matchingRound", round);
        activity?.SetTag("candidateRank", ordinal);
        try
        {
            var outcome = await WithLocalFailureSemanticsAsync(
                () => ReconcileCoreAsync(tripId, round, ordinal, retryNotObserved, ct), ct);
            SafeTelemetry.Try(() => Observe(activity, outcome));
            SafeTelemetry.Try(() => activity?.SetTag("reconcileResult", MatchingTelemetry.ExecutionToken(outcome.Kind)));
            SafeTelemetry.Try(() => logger?.LogInformation(
                "matching.reconcile {ReconcileResult} tripId={TripId} matchingRound={MatchingRound} candidateRank={CandidateRank} " +
                "driverId={DriverId} reservationId={ReservationId} unknownOutcome={UnknownOutcome}",
                MatchingTelemetry.ExecutionToken(outcome.Kind), tripId, round, ordinal,
                outcome.Identity?.DriverId, outcome.Identity?.ReservationId, outcome.Kind is AttemptExecutionKind.Unresolved or AttemptExecutionKind.DependencyUnavailable));
            return outcome;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            activity?.SetTag("reconcileResult", "fault");
            throw;
        }
    }

    private async Task<AttemptExecutionOutcome> ReconcileCoreAsync(Guid tripId, int round, int ordinal,
        bool retryNotObserved, CancellationToken ct)
    {
        var inspection = await claims.InspectAttemptAsync(tripId, round, ordinal, ct);
        if (inspection is not MatchingAttemptInspectOutcome.Found found)
            return new(inspection switch
            {
                MatchingAttemptInspectOutcome.ValidationFailure => AttemptExecutionKind.ValidationFailure,
                MatchingAttemptInspectOutcome.DependencyUnavailable => AttemptExecutionKind.DependencyUnavailable,
                _ => AttemptExecutionKind.LocalState
            }, inspection.GetType().Name);
        var view = found.Attempt;
        var id = new ClaimedAttempt(view.TripId, view.MatchingRound, view.Ordinal, view.DriverId, view.ReservationId, view.ObservedDriverVersion);
        var snapshot = await InspectAsync(id, ct);
        if (snapshot is null)
            return new(AttemptExecutionKind.InvariantError, "inspected-attempt-missing", id);
        if (snapshot.Status is not (MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown))
            return new(AttemptExecutionKind.LocalState, "no-reconciliation-required", id, snapshot.Status);
        // Reconciliation does not check candidate permission. Cancellation cannot
        // erase uncertainty; Driver's existing R must still be observed.
        // Counted only when an IN_FLIGHT/UNKNOWN attempt is actually reconciled;
        // a no-op inspection never increments this family.
        SafeTelemetry.Try(() => MatchingTelemetry.Reconciliations.Add(1));
        return await InteractAsync(snapshot, queryFirst: true, retryNotObserved, ct);
    }

    private sealed record Snapshot(ClaimedAttempt Identity, string Status, DateTime UpdatedAt,
        long WorkflowRevision, int CurrentStage, int StageNo, long? CancellationSourceVersion, bool CancelRequested);

    private static async Task<AttemptExecutionOutcome> WithLocalFailureSemanticsAsync(
        Func<Task<AttemptExecutionOutcome>> execute, CancellationToken ct)
    {
        try { return await execute(); }
        catch (Exception ex) when (MatchingAttemptClaimService.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (MatchingAttemptClaimService.IsConnectionFailure(ex, ct))
        {
            return new(AttemptExecutionKind.DependencyUnavailable, "matching-db:operation-unconfirmed-inspect-same-attempt");
        }
    }

    private async Task<Snapshot?> InspectAsync(ClaimedAttempt id, CancellationToken ct)
    {
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.RepeatableRead, ct);
        var row = await db.MatchingAttempts.AsNoTracking().SingleOrDefaultAsync(a =>
            a.TripId == id.TripId && a.MatchingRound == id.MatchingRound && a.Ordinal == id.Ordinal, ct);
        if (row is null) return null;
        if (!SameIdentity(row, id)) throw new InvalidOperationException("Durable attempt identity changed.");
        SafeTelemetry.Try(() => Activity.Current?.SetTag("stage", $"S{row.StageNo}"));
        var round = await db.MatchingRounds.AsNoTracking().SingleAsync(r => r.TripId == id.TripId && r.MatchingRound == id.MatchingRound, ct);
        return new(id, row.Status, row.UpdatedAt, round.WorkflowRevision, round.CurrentStage, row.StageNo,
            round.CancellationSourceVersion, round.CancelRequested);
    }

    private async Task<AttemptExecutionOutcome> InteractAsync(Snapshot snapshot, bool queryFirst, bool retryNotObserved, CancellationToken ct)
    {
        ReservationEvidence? evidence = null;
        var reserveCalls = 0;
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(AuthorityBudget);
        try
        {
            if (queryFirst)
            {
                var reply = await authority.QueryAsync(snapshot.Identity, budget.Token, ct).WaitAsync(budget.Token);
                evidence = ReservationEvidence.Query(snapshot.Identity, reply);
                if (retryNotObserved && reply is ReservationQueryReply.NotObserved && evidence.Kind == AttemptExecutionKind.Unresolved &&
                    !snapshot.CancelRequested &&
                    await gate.CheckAsync(snapshot.Identity.TripId, snapshot.Identity.MatchingRound, budget.Token).WaitAsync(budget.Token)
                        == CandidateStartVerdict.Permitted)
                {
                    var denied = await AdmitRetryAsync(snapshot, budget.Token);
                    if (denied is not null) return denied;
                    // Existing operation only, exactly one reserve per invocation.
                    // Negative retry replies never erase a possibly committed R.
                    reserveCalls++;
                    var retry = await authority.ReserveAsync(snapshot.Identity, budget.Token, ct).WaitAsync(budget.Token);
                    evidence = ReservationEvidence.Reserve(snapshot.Identity, retry);
                }
            }
            else
            {
                reserveCalls++;
                var reply = await authority.ReserveAsync(snapshot.Identity, budget.Token, ct).WaitAsync(budget.Token);
                evidence = ReservationEvidence.Reserve(snapshot.Identity, reply);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            // Never classify caller cancellation as remote rejection. If this
            // bounded best-effort write cannot commit, IN_FLIGHT still fences later attempts.
            using var cleanup = new CancellationTokenSource(AuthorityBudget);
            await FinalizeAsync(snapshot, ReservationEvidence.Unresolved("caller-cancelled:remote-effect-unknown"), cleanup.Token);
            throw;
        }
        catch (OperationCanceledException) when (budget.IsCancellationRequested)
        {
            evidence = ReservationEvidence.Unresolved("authority-timeout:remote-effect-unknown");
        }
        catch (TimeoutException)
        {
            evidence = ReservationEvidence.Unresolved("transport-timeout:remote-effect-unknown");
        }
        catch (HttpRequestException)
        {
            evidence = new(null, AttemptExecutionKind.DependencyUnavailable, "degraded:driver-transport-unavailable");
        }
        finally
        {
            // Execution attempts, not distinct business operations: the durable
            // attempt ledger remains the logical-operation count. A canceled or
            // unconfirmed command is still an execution and is classified
            // unknown; only conclusive evidence may label it reserved/rejected.
            SafeTelemetry.Try(() =>
            {
                var outcome = evidence is null || evidence.Kind == AttemptExecutionKind.DependencyUnavailable
                    ? "unknown"
                    : MatchingTelemetry.ExecutionToken(evidence.Kind);
                for (var call = 0; call < reserveCalls; call++)
                    SafeTelemetry.Try(() => MatchingTelemetry.Attempts.Add(1,
                        new KeyValuePair<string, object?>("phase", queryFirst ? "reconcile" : "start"),
                        new KeyValuePair<string, object?>("outcome", outcome)));
            });
        }
        // Positive evidence remains attached to this exact old identity for cleanup.
        // It never changes a replacement round or establishes current Trip authority.
        var resolved = evidence ?? ReservationEvidence.Unresolved("unclassified:remote-effect-unknown");
        var result = await FinalizeAsync(snapshot, resolved, ct);
        if (resolved.Kind == AttemptExecutionKind.Unresolved && resolved.Reason.Contains("timeout", StringComparison.Ordinal) &&
            faultpoints?.AfterReserveTimeoutBeforeReconcile is { } afterTimeout)
            await afterTimeout(snapshot.Identity, ct);
        return result;
    }

    private async Task<bool> CurrentPermissionAsync(ClaimedAttempt id, CancellationToken ct)
    {
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(AuthorityBudget);
        try { return await gate.CheckAsync(id.TripId, id.MatchingRound, budget.Token).WaitAsync(budget.Token) == CandidateStartVerdict.Permitted; }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { return false; }
        catch (TimeoutException) { return false; }
        catch (HttpRequestException) { return false; }
    }

    private async Task<AttemptExecutionOutcome> FinalizeAsync(Snapshot snapshot, ReservationEvidence evidence, CancellationToken ct)
    {
        var id = snapshot.Identity;
        try
        {
            await using var db = new MatchingDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.ReadCommitted, ct);
            var status = await MatchingAttemptClaimService.LockRoundAsync(db, id.TripId, id.MatchingRound, ct);
            if (status != MatchingRoundStatuses.Processing)
                return new(AttemptExecutionKind.StaleObservation, "round-no-longer-eligible", id);
            // The snapshot was read before the authority call; cancellation or
            // another revision bump may have committed since. Progress must
            // carry the revision written by THIS transaction.
            var currentRevision = await db.MatchingRounds.AsNoTracking()
                .Where(r => r.TripId == id.TripId && r.MatchingRound == id.MatchingRound)
                .Select(r => r.WorkflowRevision)
                .SingleAsync(ct);
            var rows = await db.MatchingAttempts.AsNoTracking().Where(a =>
                a.TripId == id.TripId && a.MatchingRound == id.MatchingRound).OrderBy(a => a.Ordinal).ToListAsync(ct);
            if (rows.Where((row, index) => row.Ordinal != index).Any())
                return new(AttemptExecutionKind.InvariantError, "non-dense-ledger", id);
            var row = rows.SingleOrDefault(a => a.Ordinal == id.Ordinal);
            if (row is null || !SameIdentity(row, id))
                return new(AttemptExecutionKind.InvariantError, "finalization-binding-mismatch", id);
            if (row.Status is MatchingAttemptStatuses.Reserved or MatchingAttemptStatuses.Rejected)
                return new(row.Status == evidence.TerminalStatus ? evidence.Kind : AttemptExecutionKind.StaleObservation,
                    "durable-decision-preserved", id, row.Status, evidence.DriverVersion);
            if (row.Status != snapshot.Status || row.UpdatedAt != snapshot.UpdatedAt)
                return new(AttemptExecutionKind.StaleObservation, "attempt-changed-during-authority-call", id, row.Status);
            if (row.Status is not (MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown) ||
                rows.Any(a => a.Ordinal < id.Ordinal && a.Status != MatchingAttemptStatuses.Rejected) ||
                rows.Any(a => a.Ordinal != id.Ordinal && a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown or MatchingAttemptStatuses.Reserved))
                return new(AttemptExecutionKind.InvariantError, "finalization-ordering-violation", id, row.Status);
            var next = evidence.TerminalStatus ?? MatchingAttemptStatuses.Unknown;
            if (next != row.Status)
            {
                var now = clock.GetUtcNow().UtcDateTime;
                var changed = await db.Database.ExecuteSqlInterpolatedAsync($"""
                    UPDATE matching_attempts SET status = {next}, updated_at = {now}
                    WHERE trip_id = {id.TripId} AND matching_round = {id.MatchingRound} AND ordinal = {id.Ordinal}
                    AND driver_id = {id.DriverId} AND reservation_id = {id.ReservationId}
                    AND observed_driver_version = {id.ObservedDriverVersion} AND status = {snapshot.Status}
                    AND updated_at = {snapshot.UpdatedAt}
                    """, ct);
                if (changed != 1) throw new InvalidOperationException("Guarded finalization did not update exactly one attempt.");
                if (next == MatchingAttemptStatuses.Reserved)
                {
                    // Legacy rounds keep the original contract. Progressive winners close
                    // the workflow in the same transaction as the exact attempt.
                    var resultId = Guid.NewGuid();
                    await db.Database.ExecuteSqlInterpolatedAsync($"""
                        UPDATE matching_rounds SET status = 'RESERVED', selected_driver_id = {id.DriverId},
                        winning_reservation_id = {id.ReservationId}, result_identity = {resultId},
                        workflow_revision = workflow_revision + 1, updated_at = {now}
                        WHERE trip_id = {id.TripId} AND matching_round = {id.MatchingRound} AND progressive AND status = 'PROCESSING'
                        """, ct);
                    await db.Database.ExecuteSqlInterpolatedAsync($"""
                        UPDATE matching_stages SET "Status" = 'RESERVED', "UpdatedAt" = {now}
                        WHERE "TripId" = {id.TripId} AND "MatchingRound" = {id.MatchingRound} AND "StageNo" = {row.StageNo}
                        """, ct);
                }
                else await MatchingAttemptClaimService.TouchProgressiveAsync(db, id.TripId, id.MatchingRound, now, ct);

                if (next is MatchingAttemptStatuses.Unknown or MatchingAttemptStatuses.Reserved)
                {
                    var input = await db.MatchingInputs.AsNoTracking().SingleOrDefaultAsync(x =>
                        x.TripId == id.TripId && x.MatchingRound == id.MatchingRound, ct);
                    MatchingProgressOutbox.Enqueue(db, id.TripId, id.MatchingRound, row.StageNo,
                        next == MatchingAttemptStatuses.Unknown ? "UNKNOWN" : "RESERVED",
                        currentRevision + 1, now,
                        input?.CorrelationId ?? id.TripId.ToString("D"),
                        input?.MessageId.ToString("D") ?? id.ReservationId.ToString("D"));
                    await db.SaveChangesAsync(ct);
                }
            }
            await tx.CommitAsync(ct);
            return new(evidence.Kind, evidence.Reason, id, next, evidence.DriverVersion);
        }
        catch (Exception ex) when (MatchingAttemptClaimService.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (MatchingAttemptClaimService.IsConnectionFailure(ex, ct))
        {
            // Includes commit-ack ambiguity: inspect the SAME attempt later.
            return new(AttemptExecutionKind.DependencyUnavailable, "matching-db:commit-unconfirmed-inspect-same-attempt", id);
        }
    }

    private static bool SameIdentity(MatchingAttemptRecord row, ClaimedAttempt id) =>
        row.TripId == id.TripId && row.MatchingRound == id.MatchingRound && row.Ordinal == id.Ordinal &&
        row.DriverId == id.DriverId && row.ReservationId == id.ReservationId && row.ObservedDriverVersion == id.ObservedDriverVersion;

    private async Task<AttemptExecutionOutcome?> AdmitRetryAsync(Snapshot snapshot, CancellationToken ct)
    {
        var id = snapshot.Identity;
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.ReadCommitted, ct);
        var status = await MatchingAttemptClaimService.LockRoundAsync(db, id.TripId, id.MatchingRound, ct);
        if (status != MatchingRoundStatuses.Processing)
            return new(AttemptExecutionKind.StaleObservation, "retry-round-no-longer-eligible", id);
        var round = await db.MatchingRounds.AsNoTracking().SingleAsync(r => r.TripId == id.TripId && r.MatchingRound == id.MatchingRound, ct);
        if (round.CancelRequested)
            return new(AttemptExecutionKind.NotPermitted, "retry-durable-cancellation", id);
        if (await db.MatchingRounds.AnyAsync(r => r.TripId == id.TripId && r.MatchingRound > id.MatchingRound, ct))
            return new(AttemptExecutionKind.NotPermitted, "retry-round-superseded", id);
        if (round.WorkflowRevision != snapshot.WorkflowRevision || round.CurrentStage != snapshot.CurrentStage ||
            round.CancellationSourceVersion != snapshot.CancellationSourceVersion)
            return new(AttemptExecutionKind.StaleObservation, "retry-workflow-observation-changed", id);
        var rows = await db.MatchingAttempts.AsNoTracking().Where(a => a.TripId == id.TripId && a.MatchingRound == id.MatchingRound)
            .OrderBy(a => a.Ordinal).ToListAsync(ct);
        var row = rows.SingleOrDefault(a => a.Ordinal == id.Ordinal);
        if (row is null || !SameIdentity(row, id))
            return new(AttemptExecutionKind.InvariantError, "retry-binding-mismatch", id);
        if (row.Status != snapshot.Status || row.UpdatedAt != snapshot.UpdatedAt || row.StageNo != snapshot.StageNo ||
            row.Status is not (MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown))
            return new(AttemptExecutionKind.StaleObservation, "retry-attempt-observation-changed", id, row.Status);
        if (rows.Where((a, index) => a.Ordinal != index).Any() ||
            rows.Any(a => a.Ordinal < id.Ordinal && a.Status != MatchingAttemptStatuses.Rejected) ||
            rows.Any(a => a.Ordinal != id.Ordinal && a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown or MatchingAttemptStatuses.Reserved))
            return new(AttemptExecutionKind.InvariantError, "retry-round-ledger-violation", id, row.Status);
        if (round.Progressive)
        {
            if (row.StageNo != round.CurrentStage)
                return new(AttemptExecutionKind.InvariantError, "retry-stage-ownership-mismatch", id, row.Status);
            await ProgressiveLedgerValidator.ValidateAsync(db, round, rows, ct);
        }
        // Final local admission follows the awaited permission observation.
        // Finish and release this lock BEFORE Driver I/O. Cancellation after
        // admission can still race remotely and requires exact late cleanup.
        await tx.CommitAsync(ct);
        return null;
    }
}
