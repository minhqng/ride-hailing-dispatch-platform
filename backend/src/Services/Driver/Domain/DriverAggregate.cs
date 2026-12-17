namespace Driver.Domain;

/// <summary>
/// Pure Driver aggregate. Domain state guards only (legal source state plus version
/// increment): no persistence, OCC or reservation identity fencing. Version increments on
/// every legal transition; illegal transitions are rejected without mutation.
/// </summary>
public sealed class DriverAggregate
{
    public string DriverId { get; }
    public DriverStatus Status { get; private set; }
    public int Version { get; private set; }

    /// <summary>
    /// Current reservation identity when <see cref="Status"/> is
    /// <see cref="DriverStatus.Reserved"/>. Null otherwise.
    /// </summary>
    public Guid? ReservationId { get; private set; }

    /// <summary>
    /// Trip currently owning this driver when <see cref="Status"/> is
    /// <see cref="DriverStatus.Reserved"/> (or later <c>OnTrip</c>).
    /// Null otherwise.
    /// </summary>
    public Guid? ReservedTripId { get; private set; }

    public DriverAggregate(string driverId, DriverStatus status, int version)
        : this(driverId, status, version, reservationId: null, reservedTripId: null)
    {
    }

    public DriverAggregate(
        string driverId,
        DriverStatus status,
        int version,
        Guid? reservationId,
        Guid? reservedTripId)
    {
        DriverId = driverId;
        Status = status;
        Version = version;
        ReservationId = reservationId;
        ReservedTripId = reservedTripId;
    }

    public bool TryGoOnline(bool locationValidAndFresh)
    {
        // OFFLINE → AVAILABLE only with valid/fresh location; the caller supplies the
        // evaluated flag.
        if (Status != DriverStatus.Offline) return false;
        if (!locationValidAndFresh) return false;
        Status = DriverStatus.Available;
        Version++;
        return true;
    }

    public bool TryGoOffline()
    {
        // AVAILABLE → OFFLINE. RESERVED/ON_TRIP go offline only through an explicit policy
        // path, never a blind overwrite.
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Offline;
        Version++;
        return true;
    }

    /// <summary>
    /// Fenced reservation guard (AVAILABLE → RESERVED with identity). Single coherent
    /// version source: the caller hydrates at the locked-row version v, calls this exactly
    /// once, and persists the resulting v+1. Returns false without mutation unless status is
    /// AVAILABLE and both identities are non-empty.
    /// </summary>
    public bool TryReserve(Guid reservationId, Guid tripId)
    {
        if (reservationId == Guid.Empty || tripId == Guid.Empty) return false;
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Reserved;
        ReservationId = reservationId;
        ReservedTripId = tripId;
        Version++;
        return true;
    }

    /// <summary>
    /// Structural guard only (AVAILABLE → RESERVED). It provides no OCC or reservation
    /// identity fencing and must not be mistaken for ReserveDriver. Prefer
    /// <see cref="TryReserve(Guid, Guid)"/>.
    /// </summary>
    public bool TryReserve()
    {
        // Domain guard only; DB OCC and identity fencing live in the application layer.
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Reserved;
        Version++;
        return true;
    }

    /// <summary>
    /// Structural guard only (RESERVED → AVAILABLE/OFFLINE). It carries no reservation
    /// identity, so a stale release must not use it to free a newer reservation.
    /// Prefer <see cref="TryReleaseExact(Guid, Guid)"/>.
    /// </summary>
    public bool TryRelease(bool goOffline = false)
    {
        if (Status != DriverStatus.Reserved) return false;
        Status = goOffline ? DriverStatus.Offline : DriverStatus.Available;
        Version++;
        return true;
    }

    /// <summary>
    /// Fenced release guard (RESERVED(R,T) → AVAILABLE with exact identity). The caller
    /// proves the current row is RESERVED under exactly (reservationId, tripId); this then
    /// clears the identity and increments once. The target is always AVAILABLE; OFFLINE is
    /// reachable only via explicit <see cref="TryGoOffline"/>. Stale or empty identity, or
    /// non-RESERVED status, returns false without mutation.
    /// </summary>
    public bool TryReleaseExact(Guid reservationId, Guid tripId)
    {
        if (reservationId == Guid.Empty || tripId == Guid.Empty) return false;
        if (Status != DriverStatus.Reserved) return false;
        if (ReservationId != reservationId || ReservedTripId != tripId) return false;
        Status = DriverStatus.Available;
        ReservationId = null;
        ReservedTripId = null;
        Version++;
        return true;
    }

    /// <summary>
    /// Structural guard only (RESERVED → ON_TRIP); verifies state shape only. Trip start
    /// additionally requires the current assignment context and Trip-side guards.
    /// </summary>
    public bool TryMarkOnTrip()
    {
        if (Status != DriverStatus.Reserved) return false;
        Status = DriverStatus.OnTrip;
        Version++;
        return true;
    }

    /// <summary>Exact assignment guard; trusted Trip authorization belongs to the application boundary.</summary>
    public bool TryMarkOnTripExact(Guid reservationId, Guid tripId)
    {
        if (reservationId == Guid.Empty || tripId == Guid.Empty || Status != DriverStatus.Reserved ||
            ReservationId != reservationId || ReservedTripId != tripId) return false;
        Status = DriverStatus.OnTrip;
        Version++;
        return true;
    }

    public bool TryCompleteTripExact(Guid reservationId, Guid tripId)
    {
        if (reservationId == Guid.Empty || tripId == Guid.Empty || Status != DriverStatus.OnTrip ||
            ReservationId != reservationId || ReservedTripId != tripId) return false;
        Status = DriverStatus.Available;
        ReservationId = null;
        ReservedTripId = null;
        Version++;
        return true;
    }

    public bool TryCompleteTrip(bool goOffline = false)
    {
        if (Status != DriverStatus.OnTrip) return false;
        Status = goOffline ? DriverStatus.Offline : DriverStatus.Available;
        Version++;
        return true;
    }
}
