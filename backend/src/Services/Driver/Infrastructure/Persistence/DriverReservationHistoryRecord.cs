namespace Driver.Infrastructure.Persistence;

/// <summary>
/// Bounded release-reason vocabulary shared by the W7 history table CHECK
/// and the <c>ReleaseDriverService</c> validation gate. The two must agree:
/// any reason persisted here passed the service gate first, and the CHECK
/// is defense-in-depth against out-of-band writers.
/// </summary>
public static class DriverHistoryReasons
{
    public const string Released = "released";
    public const string Rejected = "rejected";
    public const string Expired = "expired";
    public const string Cancelled = "cancelled";
    public const string Rescue = "rescue";

    public static bool IsAllowed(string? reason) => reason switch
    {
        Released => true,
        Rejected => true,
        Expired => true,
        Cancelled => true,
        Rescue => true,
        _ => false,
    };

    /// <summary>
    /// CHECK predicate fragment. Must enumerate <see cref="IsAllowed"/>
    /// exactly; reviewed together with it.
    /// </summary>
    public const string CheckPredicate =
        "release_reason IS NULL OR release_reason IN ('released', 'rejected', 'expired', 'cancelled', 'rescue')";
}

/// <summary>
/// One durable reservation identity record (B-W07 Slice 1).
///
/// The FIRST successful <c>ReserveDriver</c> for a reservationId R inserts
/// this row in the SAME Driver-local transaction that flips the driver to
/// <c>RESERVED(R,T)</c>. The <c>reservation_id</c> primary key is the
/// cross-generation defense: after <c>ReleaseDriver</c> clears the current
/// row identity, R can never become a NEW reservation again — not on the
/// same driver, not on another driver — because the PK still names its
/// original <c>(driver_id, trip_id)</c> binding.
///
/// Identity rule: <c>reservationId → exactly one original (D, T)</c>.
/// D/T are never updated for an existing R. A release sets
/// <c>released_at / release_reason</c> once; replayed releases change
/// nothing.
///
/// No FK to <c>drivers</c> by design: this table is the immutable identity
/// authority and must survive independently of driver-row lifecycle
/// (drivers are never deleted, but history ordering must never depend on
/// that). Referential shape is enforced by the owning services plus
/// targeted PK lookups — never by a full scan.
/// </summary>
public sealed class DriverReservationHistoryRecord
{
    public Guid ReservationId { get; private set; }

    public string DriverId { get; private set; } = string.Empty;

    public Guid TripId { get; private set; }

    public DateTime ReservedAt { get; private set; }

    public DateTime? ReleasedAt { get; private set; }

    public string? ReleaseReason { get; private set; }

    /// <summary>
    /// Committed driver version at which R became current (v+1 of the
    /// reserving transition). Audit/correlation only, never a fence.
    /// </summary>
    public int VersionAtReserve { get; private set; }

    public int? MatchingRound { get; private set; }
    public string? CorrelationId { get; private set; }
    public string? CausationId { get; private set; }

    public DateTime? StartedAt { get; private set; }
    public int? VersionAtStart { get; private set; }
    public int? StartExpectedVersion { get; private set; }
    public string? StartSource { get; private set; }
    public Guid? StartOperationId { get; private set; }
    public string? StartCorrelationId { get; private set; }
    public string? StartCausationId { get; private set; }
    public bool? StartLineagePresent { get; private set; }
    public int? StartLineageRound { get; private set; }
    public DateTime? CompletedAt { get; private set; }
    public int? VersionAtCompletion { get; private set; }
    public int? CompletionExpectedVersion { get; private set; }
    public string? CompletionSource { get; private set; }
    public Guid? CompletionOperationId { get; private set; }
    public string? CompletionCorrelationId { get; private set; }
    public string? CompletionCausationId { get; private set; }
    public bool? CompletionLineagePresent { get; private set; }
    public int? CompletionLineageRound { get; private set; }

    // EF Core materialization only.
    private DriverReservationHistoryRecord()
    {
    }

    public static DriverReservationHistoryRecord AtReserve(
        Guid reservationId,
        string driverId,
        Guid tripId,
        DateTime reservedAtUtc,
        int versionAtReserve)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);

        return new DriverReservationHistoryRecord
        {
            ReservationId = reservationId,
            DriverId = driverId,
            TripId = tripId,
            ReservedAt = DateTime.SpecifyKind(reservedAtUtc, DateTimeKind.Utc),
            ReleasedAt = null,
            ReleaseReason = null,
            VersionAtReserve = versionAtReserve,
        };
    }
}
