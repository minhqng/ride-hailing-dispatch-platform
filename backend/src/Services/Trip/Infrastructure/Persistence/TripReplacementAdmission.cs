namespace Trip.Infrastructure.Persistence;

/// <summary>
/// Durable Trip-owned authorization for exactly one W11 replacement round.
/// Written in the same transaction that concludes the rescue, after the exact
/// old release (and, when required, exact void) is conclusive. It is never a
/// distributed lock: Matching must still obtain a fresh permission observation
/// and Trip remains the final assignment authority through its Version guard.
///
/// Revocation is explicit (<see cref="RevokedAt"/>) and the authority also
/// re-reads the live Trip state, so a cancellation/assignment that lands after
/// a permission check cannot produce a second authoritative replacement.
/// </summary>
public sealed class TripReplacementAdmission
{
    public Guid TripId { get; set; }
    public int SupersededMatchingRound { get; set; }
    public int NewMatchingRound { get; set; }
    public string DriverId { get; set; } = "";
    public Guid ReservationId { get; set; }

    /// <summary>Stable A-owned operation identity published as CausationId.</summary>
    public Guid SourceOperationId { get; set; }

    /// <summary>Trip revision after the rescue conclusion, carried as AggregateVersion.</summary>
    public long TripVersion { get; set; }

    public DateTime AdmittedAt { get; set; }
    public DateTime? RevokedAt { get; set; }
    public string? RevokedReason { get; set; }
}
