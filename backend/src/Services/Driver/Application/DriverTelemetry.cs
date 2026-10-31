using System.Diagnostics;
using System.Diagnostics.Metrics;

namespace Driver.Application;

/// <summary>
/// Driver-owned observability surface (B-W12-01/B-W12-03). High-cardinality
/// identities (driver/trip/reservation) exist only on traces and structured
/// logs; metric tags stay a bounded outcome/reason vocabulary. Telemetry never
/// mutates durable state, advances a transition or changes a reserve/release
/// decision.
/// </summary>
public static class DriverTelemetry
{
    public const string Name = "RideHailing.Driver";

    public static readonly ActivitySource Source = new(Name, "1.0.0");
    public static readonly Meter Meter = new(Name, "1.0.0");

    public static readonly Counter<long> ReserveSuccess =
        Meter.CreateCounter<long>("reserve_success_total", "reservations",
            "Confirmed Driver reservations (first commit or exact replay).");
    public static readonly Counter<long> ReserveConflict =
        Meter.CreateCounter<long>("reserve_conflict_total", "reservations",
            "Expected business conflicts (OCC/ownership/state/never-committed rejection).");
    public static readonly Counter<long> ReserveUnknown =
        Meter.CreateCounter<long>("reserve_unknown_total", "reservations",
            "Reserve outcomes whose durable effect is not conclusively known.");
    public static readonly Counter<long> StaleReleaseRejected =
        Meter.CreateCounter<long>("stale_release_rejected_total", "reservations",
            "Exact-release requests rejected because the requested reservation is not the current owner.");
    public static readonly Counter<long> ReleaseSuccess =
        Meter.CreateCounter<long>("release_success_total", "reservations",
            "Guarded Driver releases that succeeded or replayed the exact same release.");
    public static readonly Counter<long> ReleaseUnknown =
        Meter.CreateCounter<long>("release_unknown_total", "reservations",
            "Release outcomes whose durable effect is not conclusively known.");

    /// <summary>
    /// Classifies a reserve outcome once. The same classification drives the
    /// span tag, the structured log and exactly one metric family, so a
    /// conflicted or uncertain outcome can never also be counted as success.
    /// </summary>
    public static ReserveObservation Observe(ReserveDriverOutcome outcome)
    {
        ArgumentNullException.ThrowIfNull(outcome);
        return outcome switch
        {
            ReserveDriverOutcome.Reserved reserved => new("reserved", true, false, false,
                "success", reserved.Version),
            ReserveDriverOutcome.ReplaySuccess replay => new("replay", true, false, false,
                "success", replay.Version),
            ReserveDriverOutcome.DefinitivelyRejected rejected => new("definitively-rejected", false, true, false,
                ReasonClass(rejected.Reason)),
            ReserveDriverOutcome.DifferentReservationConflict conflict => new("different-reservation-conflict", false, true, false,
                ReasonClass(conflict.Reason)),
            ReserveDriverOutcome.VersionConflict version => new("version-conflict", false, true, false,
                "version", version.CurrentVersion),
            ReserveDriverOutcome.NotAvailable notAvailable => new("not-available", false, true, false,
                "state"),
            ReserveDriverOutcome.NotFound => new("not-found", false, true, false, "not-found"),
            ReserveDriverOutcome.ValidationFailure => new("validation-failure", false, false, false,
                "validation"),
            ReserveDriverOutcome.DependencyUnavailable => new("unknown", false, false, true,
                "dependency"),
            _ => new("unknown", false, false, true, "unclassified")
        };
    }

    public static void RecordReserve(ReserveObservation observation, Activity? activity)
    {
        activity?.SetTag("reserveResult", observation.Result);
        if (observation.ResultingVersion is { } version)
            activity?.SetTag("resultingVersion", version);
        if (observation.Success)
            ReserveSuccess.Add(1, new KeyValuePair<string, object?>("outcome", observation.Result));
        else if (observation.Conflict)
            ReserveConflict.Add(1, new KeyValuePair<string, object?>("reason", observation.Reason));
        else if (observation.Unknown)
            ReserveUnknown.Add(1, new KeyValuePair<string, object?>("reason", observation.Reason));
    }

    public static string ObserveRelease(ReleaseDriverOutcome outcome) => outcome switch
    {
        ReleaseDriverOutcome.Released => "released",
        ReleaseDriverOutcome.ReplayAlreadyReleased => "replay",
        ReleaseDriverOutcome.StaleReservationConflict => "stale-rejected",
        ReleaseDriverOutcome.NotApplicable => "not-applicable",
        ReleaseDriverOutcome.NotFound => "not-found",
        ReleaseDriverOutcome.ValidationFailure => "validation-failure",
        ReleaseDriverOutcome.DependencyUnavailable => "unknown",
        _ => "unknown"
    };

    public static void RecordRelease(Activity? activity, ReleaseDriverOutcome outcome)
    {
        var result = ObserveRelease(outcome);
        activity?.SetTag("releaseResult", result);
        switch (outcome)
        {
            case ReleaseDriverOutcome.Released released:
                activity?.SetTag("resultingVersion", released.Version);
                ReleaseSuccess.Add(1, new KeyValuePair<string, object?>("outcome", "released"));
                break;
            case ReleaseDriverOutcome.ReplayAlreadyReleased replay:
                activity?.SetTag("resultingVersion", replay.Version);
                ReleaseSuccess.Add(1, new KeyValuePair<string, object?>("outcome", "replay"));
                break;
            case ReleaseDriverOutcome.StaleReservationConflict stale:
                activity?.SetTag("staleReason", ReasonClass(stale.Reason));
                StaleReleaseRejected.Add(1, new KeyValuePair<string, object?>("reason", ReasonClass(stale.Reason)));
                break;
            case ReleaseDriverOutcome.NotApplicable notApplicable:
                activity?.SetTag("staleReason", notApplicable.Reason);
                break;
            case ReleaseDriverOutcome.DependencyUnavailable:
                activity?.SetStatus(ActivityStatusCode.Error, "release-outcome-unknown");
                ReleaseUnknown.Add(1, new KeyValuePair<string, object?>("reason", "dependency"));
                break;
        }
    }

    public static string ObserveQuery(QueryReservationOutcome outcome) => outcome switch
    {
        QueryReservationOutcome.CurrentlyOwned => "currently-owned",
        QueryReservationOutcome.DefinitivelyRejected => "definitively-rejected",
        QueryReservationOutcome.HistoricallyReleased => "historically-released",
        QueryReservationOutcome.HistoricallyCompleted => "historically-completed",
        QueryReservationOutcome.CurrentlyOwnedByOther => "currently-owned-by-other",
        QueryReservationOutcome.NotObserved => "not-observed",
        QueryReservationOutcome.ContradictoryIdentity => "contradictory-identity",
        QueryReservationOutcome.ValidationFailure => "validation-failure",
        QueryReservationOutcome.DependencyUnavailable => "dependency-unavailable",
        _ => "unclassified"
    };

    /// <summary>Bounded metric-label vocabulary: never raw untrusted text.</summary>
    public static string ReasonClass(string reason)
    {
        if (string.IsNullOrEmpty(reason)) return "other";
        var token = reason.Split(':', 2)[0];
        return token switch
        {
            "not-found" => "not-found",
            "different-reservation" => "ownership",
            "reservation-identity-unique" => "identity",
            "contradictory-trip-binding" => "trip-binding",
            "contradictory-version-binding" => "version-binding",
            "already-consumed" => "consumed",
            "active-trip-owned" => "active-trip",
            "version-conflict" => "version",
            "not-available" => "state",
            "reserve-guard-rejected" => "state",
            "stale-reservation" => "stale",
            "trip-mismatch" => "trip-binding",
            "contradictory-identity" => "identity",
            "degraded" => "dependency",
            "invalid-runtime-command" => "validation",
            _ => "other"
        };
    }

    public sealed record ReserveObservation(string Result, bool Success, bool Conflict, bool Unknown,
        string Reason, int? ResultingVersion = null);
}
