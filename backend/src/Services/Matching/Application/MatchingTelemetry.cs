using System.Diagnostics;
using System.Diagnostics.Metrics;

namespace Matching.Application;

/// <summary>
/// Matching-owned observability surface (B-W12-02/B-W12-03). Trip/round/
/// candidate identities stay on traces and structured logs; metric labels are
/// limited to bounded outcomes and legal stage numbers. Instrumentation never
/// ranks candidates, advances a round, mints a reservation, acknowledges a
/// message or triggers a retry.
/// </summary>
public static class MatchingTelemetry
{
    public const string Name = "RideHailing.Matching";

    public static readonly ActivitySource Source = new(Name, "1.0.0");
    public static readonly Meter Meter = new(Name, "1.0.0");

    /// <summary>Whole durable round pass duration, milliseconds.</summary>
    public static readonly Histogram<double> MatchingDuration =
        Meter.CreateHistogram<double>("matching_duration", "ms",
            "Duration of one durable Matching round pass.");

    /// <summary>Eligible candidates materialized into one opened stage.</summary>
    public static readonly Histogram<int> CandidateCount =
        Meter.CreateHistogram<int>("matching_candidate_count", "candidates",
            "Eligible ranked candidates admitted by one stage opening.");

    /// <summary>
    /// Driver reserve adapter executions, including calls rejected locally by
    /// the circuit breaker. This counts command execution attempts
    /// (including the single same-identity retry owned by reconciliation), not
    /// distinct business operations; the durable attempt ledger is the
    /// distinct-operation count.
    /// </summary>
    public static readonly Counter<long> Attempts =
        Meter.CreateCounter<long>("matching_attempt_total", "attempts",
            "Driver reserve command executions (execution attempts, not distinct business operations).");

    public static readonly Counter<long> StaleCandidates =
        Meter.CreateCounter<long>("matching_stale_candidate_total", "candidates",
            "Candidates excluded because their derived location evidence was stale.");

    public static readonly Counter<long> NoDriver =
        Meter.CreateCounter<long>("matching_no_driver_total", "rounds",
            "Rounds conclusively terminalized as NO_DRIVER.");

    public static readonly Counter<long> Reconciliations =
        Meter.CreateCounter<long>("reserve_reconcile_total", "attempts",
            "Executions of reservation reconciliation for an IN_FLIGHT/UNKNOWN attempt.");

    public static readonly Histogram<double> RedisGeoQueryDuration =
        Meter.CreateHistogram<double>("redis_geo_query_duration", "ms",
            "Duration of one Redis GEOSEARCH candidate discovery query.");

    public static string ExecutionToken(AttemptExecutionKind kind) => kind switch
    {
        AttemptExecutionKind.Reserved => "reserved",
        AttemptExecutionKind.Rejected => "rejected",
        AttemptExecutionKind.Unresolved => "unknown",
        AttemptExecutionKind.NotPermitted => "not-permitted",
        AttemptExecutionKind.ValidationFailure => "validation-failure",
        AttemptExecutionKind.InvariantError => "invariant-error",
        AttemptExecutionKind.DependencyUnavailable => "dependency-unavailable",
        AttemptExecutionKind.StaleObservation => "stale-observation",
        AttemptExecutionKind.LocalState => "local-state",
        _ => "unclassified"
    };

    public static string PassToken(MatchingPassKind kind) => kind switch
    {
        MatchingPassKind.NoWork => "no-work",
        MatchingPassKind.Progressed => "progressed",
        MatchingPassKind.Waiting => "waiting",
        MatchingPassKind.Terminal => "terminal",
        MatchingPassKind.Faulted => "faulted",
        _ => "unclassified"
    };
}
