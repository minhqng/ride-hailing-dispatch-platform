using RideHailing.Observability;
using System.Diagnostics;
using Matching.Infrastructure.Persistence;

namespace Matching.Application;

public enum MatchingPassKind { NoWork, Progressed, Waiting, Terminal, Faulted }
public sealed record MatchingPassOutcome(MatchingPassKind Kind, string Reason, int Starts = 0);

/// <summary>
/// One bounded, explicitly invoked pass over a durable progressive round.
/// Every step is an existing Matching-local operation or authority call; the
/// runner adds no state and can be re-entered after a crash. Claims, round
/// revision checks and Trip/Driver fences remain the safety authorities.
/// </summary>
public sealed class MatchingWorkflowRunner(
    ProgressiveMatchingService workflow,
    MatchingReservationExecutionService execution,
    MatchingOrdinaryOptions options,
    ILogger<MatchingWorkflowRunner>? logger = null)
{
    public async Task<MatchingPassOutcome> RunOnceAsync(Guid tripId, int round, CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => MatchingTelemetry.Source.StartActivity("matching.pass"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("matchingRound", round);
        var startedAt = Stopwatch.GetTimestamp();
        MatchingPassOutcome outcome;
        try { outcome = await RunCoreAsync(tripId, round, ct); }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        { outcome = new(MatchingPassKind.Waiting, "pass-budget"); }
        catch
        {
            var elapsed = Stopwatch.GetElapsedTime(startedAt).TotalMilliseconds;
            SafeTelemetry.Try(() => MatchingTelemetry.MatchingDuration.Record(elapsed,
                new KeyValuePair<string, object?>("outcome", "faulted")));
            activity?.SetTag("stage", "faulted");
            activity?.SetStatus(ActivityStatusCode.Error, "pass-faulted");
            throw;
        }
        var duration = Stopwatch.GetElapsedTime(startedAt).TotalMilliseconds;
        SafeTelemetry.Try(() =>
        {
            var kind = MatchingTelemetry.PassToken(outcome.Kind);
            SafeTelemetry.Try(() => MatchingTelemetry.MatchingDuration.Record(duration, new KeyValuePair<string, object?>("outcome", kind)));
            activity?.SetTag("stage", kind);
            activity?.SetTag("passReason", outcome.Reason);
            activity?.SetTag("starts", outcome.Starts);
            activity?.SetTag("matchingDurationMs", duration);
            SafeTelemetry.Try(() => logger?.LogInformation(
                "matching.pass {PassOutcome} tripId={TripId} matchingRound={MatchingRound} reason={Reason} starts={Starts} durationMs={DurationMs:F1}",
                kind, tripId, round, outcome.Reason, outcome.Starts, duration));
        });
        return outcome;
    }

    private async Task<MatchingPassOutcome> RunCoreAsync(Guid tripId, int round, CancellationToken ct)
    {
        if (tripId == Guid.Empty || round < 0) return new(MatchingPassKind.NoWork, "invalid-round");
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(TimeSpan.FromSeconds(options.PassBudgetSeconds));
        var stop = budget.Token;

        var progress = await workflow.InspectAsync(tripId, round, stop);
        if (progress is null) return new(MatchingPassKind.NoWork, "round-not-found");
        if (progress.RoundStatus != MatchingRoundStatuses.Processing)
            return new(MatchingPassKind.Terminal, "round-" + progress.RoundStatus);

        // Reconciliation precedes new work: an IN_FLIGHT/UNKNOWN attempt owns
        // the next decision and fences every successor.
        var active = Active(progress);
        if (active is not null)
        {
            var reconciled = await execution.ReconcileAsync(tripId, round, active.Ordinal,
                retryNotObserved: !progress.CancelRequested, stop);
            if (progress.CancelRequested)
                return await CancelAsync(tripId, round, "reconcile:" + reconciled.Reason, stop);
            return Map(reconciled, "reconcile");
        }
        if (progress.CancelRequested)
            return await CancelAsync(tripId, round, "observed", stop);

        if (progress.StageNo < 0)
        {
            var opened = await workflow.OpenStageAsync(tripId, round, 0, stop);
            if (opened.State is null) return new(MatchingPassKind.Waiting, "open-s0:" + opened.Kind);
            if (opened.Kind is not ("OPENED" or "REPLAY"))
                return new(MatchingPassKind.Waiting, "open-s0:" + opened.Kind);
        }

        var starts = 0;
        var localStateChurn = 0;
        while (starts < options.MaxStartsPerPass)
        {
            stop.ThrowIfCancellationRequested();
            progress = await workflow.InspectAsync(tripId, round, stop);
            if (progress is null) return new(MatchingPassKind.Terminal, "round-disappeared");
            if (progress.RoundStatus != MatchingRoundStatuses.Processing)
                return new(MatchingPassKind.Terminal, "round-" + progress.RoundStatus);
            if (progress.CancelRequested) return new(MatchingPassKind.Waiting, "cancelled");

            active = Active(progress);
            if (active is not null)
            {
                var reconciled = await execution.ReconcileAsync(tripId, round, active.Ordinal,
                    retryNotObserved: true, stop);
                return Map(reconciled, "reconcile");
            }

            var stage = progress.Attempts.Where(a => a.StageNo == progress.StageNo)
                .OrderBy(a => a.Ordinal).ToList();
            if (stage.Any(a => a.Status == MatchingAttemptStatuses.Reserved))
                return new(MatchingPassKind.Terminal, "round-reserved");

            var ready = stage.FirstOrDefault(a => a.Status == MatchingAttemptStatuses.Ready);
            if (ready is not null)
            {
                var outcome = await execution.StartAsync(tripId, round, ready.Ordinal, stop);
                starts++;
                switch (outcome.Kind)
                {
                    case AttemptExecutionKind.Rejected:
                        continue;
                    case AttemptExecutionKind.Reserved:
                        return new(MatchingPassKind.Progressed, "reserved", starts);
                    case AttemptExecutionKind.LocalState:
                        // A concurrent worker owns the claim; re-read and let
                        // the durable ledger decide, but never spin a pass.
                        if (++localStateChurn > 3)
                            return new(MatchingPassKind.Waiting, "local-state-churn", starts);
                        continue;
                    case AttemptExecutionKind.ValidationFailure:
                    case AttemptExecutionKind.InvariantError:
                        return new(MatchingPassKind.Faulted, outcome.Reason, starts);
                    default:
                        return new(MatchingPassKind.Waiting, "start:" + outcome.Kind + ":" + outcome.Reason, starts);
                }
            }

            // No READY attempt and no active attempt: the stage is conclusive
            // only when every attempt is durably REJECTED.
            if (stage.Any(a => a.Status != MatchingAttemptStatuses.Rejected))
                return new(MatchingPassKind.Waiting, "stage-unresolved");

            if (progress.StageNo < 2)
            {
                var opened = await workflow.OpenStageAsync(tripId, round, progress.StageNo + 1, stop);
                if (opened.State is null) return new(MatchingPassKind.Waiting, "open-next:" + opened.Kind, starts);
                if (opened.Kind is not ("OPENED" or "REPLAY"))
                    return new(MatchingPassKind.Waiting, "open-next:" + opened.Kind, starts);
                continue;
            }

            var completed = await workflow.CompleteNoDriverAsync(tripId, round,
                progress.WorkflowVersion, stop);
            return completed.Kind is "NO_DRIVER" or "REPLAY"
                ? new(MatchingPassKind.Terminal, "no-driver", starts)
                : new(MatchingPassKind.Waiting, "no-driver:" + completed.Kind, starts);
        }
        return new(MatchingPassKind.Progressed, "start-budget-reached", starts);
    }

    private async Task<MatchingPassOutcome> CancelAsync(Guid tripId, int round, string phase,
        CancellationToken ct)
    {
        var outcome = await workflow.FinalizeCancellationAsync(tripId, round, ct);
        return outcome.Kind is "CANCELLED" or "TERMINAL"
            ? new(MatchingPassKind.Terminal, "cancelled:" + phase)
            : new(MatchingPassKind.Waiting, "cancelled:" + phase + ":" + outcome.Kind);
    }

    private static MatchingAttemptRecord? Active(MatchingProgress progress) =>
        progress.Attempts.Where(a => a.Status is MatchingAttemptStatuses.InFlight or MatchingAttemptStatuses.Unknown)
            .OrderBy(a => a.Ordinal).FirstOrDefault();

    private static MatchingPassOutcome Map(AttemptExecutionOutcome outcome, string phase) => outcome.Kind switch
    {
        AttemptExecutionKind.Reserved => new(MatchingPassKind.Progressed, phase + ":reserved"),
        AttemptExecutionKind.Rejected => new(MatchingPassKind.Progressed, phase + ":rejected"),
        AttemptExecutionKind.ValidationFailure or AttemptExecutionKind.InvariantError =>
            new(MatchingPassKind.Faulted, phase + ":" + outcome.Reason),
        _ => new(MatchingPassKind.Waiting, phase + ":" + outcome.Kind + ":" + outcome.Reason)
    };
}
