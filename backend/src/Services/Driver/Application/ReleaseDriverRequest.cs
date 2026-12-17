namespace Driver.Application;

/// <summary>
/// Guarded ReleaseDriver command. Releases exactly the current reservation, fenced by
/// <c>driverId + tripId + reservationId</c>. The optional bounded <c>ReleaseReason</c> is
/// audit only, never a fence. All identities come from the caller; caller lineage does not
/// participate in the ownership fence.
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
