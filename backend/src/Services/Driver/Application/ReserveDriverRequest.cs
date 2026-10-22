namespace Driver.Application;

/// <summary>
/// W6 ReserveDriver command (B-W06-01). One narrow application primitive:
/// <c>AVAILABLE + expectedVersion → RESERVED</c> with durable reservation
/// identity. All identities arrive from the caller — the Driver service
/// never mints a reservationId, invents a version, or defaults an identity.
/// <c>reservationId</c> comes from the persisted W5 Matching attempt ledger.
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
