namespace Driver.Application;

/// <summary>
/// W7 guarded ReleaseDriver command (B-W07-02). Releases exactly the
/// CURRENT reservation: <c>driverId + tripId + reservationId</c> fencing.
/// An optional bounded <c>ReleaseReason</c> is audit only (never a fence).
/// All identities arrive from the caller — the service never mints, invents
/// or defaults an identity. Caller lineage does not participate in the
/// ownership fence: only the exact trip and reservation do (docs/01 §6.7, §6.9).
/// </summary>
public sealed record ReleaseDriverRequest(
    string DriverId,
    Guid TripId,
    Guid ReservationId,
    string? ReleaseReason = null)
{
    public RideHailing.Messaging.DriverRuntimeCommand? RuntimeCommand { get; init; }
    public Driver.Messaging.DriverEventLineage? Lineage { get; init; }

    public ReleaseDriverRequest(string DriverId, Guid TripId, Guid ReservationId,
        string? ReleaseReason, Driver.Messaging.DriverEventLineage? Lineage)
        : this(DriverId, TripId, ReservationId, ReleaseReason)
    {
        this.Lineage = Lineage;
    }
}
