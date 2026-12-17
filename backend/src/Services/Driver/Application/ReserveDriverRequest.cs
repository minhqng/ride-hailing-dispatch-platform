namespace Driver.Application;

/// <summary>
/// ReserveDriver command: <c>AVAILABLE + expectedVersion → RESERVED</c> with durable
/// reservation identity. All identities arrive from the caller; the Driver service never
/// mints a reservationId or invents a version. <c>reservationId</c> comes from the
/// Matching attempt ledger.
/// </summary>
public sealed record ReserveDriverRequest(
    string DriverId,
    Guid TripId,
    Guid ReservationId,
    int ExpectedVersion)
{
    public Driver.Messaging.DriverEventLineage? Lineage { get; init; }

    public ReserveDriverRequest(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, Driver.Messaging.DriverEventLineage? Lineage)
        : this(DriverId, TripId, ReservationId, ExpectedVersion)
    {
        this.Lineage = Lineage;
    }
}
