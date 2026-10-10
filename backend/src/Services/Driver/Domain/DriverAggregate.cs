namespace Driver.Domain;

/// <summary>
/// Pure Driver aggregate for W04 (B-W04-01).
/// Domain state guards only: legal source state + version increment.
/// No persistence, no DB/OCC, no reservation identity fencing — those
/// arrive W06/W07. Calling these methods alone never reserves, releases,
/// or moves a driver authoritatively; they are structural primitives the
/// future fenced commands will reuse. Version increments on every legal
/// transition; illegal transitions are rejected without mutation.
/// </summary>
public sealed class DriverAggregate
{
    public string DriverId { get; }
    public DriverStatus Status { get; private set; }
    public int Version { get; private set; }

    public DriverAggregate(string driverId, DriverStatus status, int version)
    {
        DriverId = driverId;
        Status = status;
        Version = version;
    }

    public bool TryGoOnline(bool locationValidAndFresh)
    {
        // B-W04-02: OFFLINE → AVAILABLE only with valid/fresh location.
        // Threshold values versioned later; caller supplies the evaluated flag.
        if (Status != DriverStatus.Offline) return false;
        if (!locationValidAndFresh) return false;
        Status = DriverStatus.Available;
        Version++;
        return true;
    }

    public bool TryGoOffline()
    {
        // Baseline W04: AVAILABLE → OFFLINE. RESERVED/ON_TRIP offline only
        // by explicit policy path (later), never blind overwrite.
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Offline;
        Version++;
        return true;
    }

    /// <summary>
    /// W4 structural guard only (AVAILABLE → RESERVED). A production
    /// reservation additionally requires W06 OCC (expected-version
    /// conditional update) plus W06/W07 reservation identity
    /// (tripId + reservationId fencing, same-R replay, conflict vs unknown).
    /// This method provides none of that and must not be mistaken for
    /// ReserveDriver.
    /// </summary>
    public bool TryReserve()
    {
        // Domain guard only (AVAILABLE → RESERVED). DB OCC + identity fencing arrive W06/W07.
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Reserved;
        Version++;
        return true;
    }

    /// <summary>
    /// W4 structural guard only (RESERVED → AVAILABLE/OFFLINE). Production
    /// release additionally requires the exact current
    /// (tripId + reservationId) fence (W07): a stale release must be a
    /// no-op, never free a newer reservation. This method carries no
    /// reservation identity and must not be mistaken for fenced release.
    /// </summary>
    public bool TryRelease(bool goOffline = false)
    {
        if (Status != DriverStatus.Reserved) return false;
        Status = goOffline ? DriverStatus.Offline : DriverStatus.Available;
        Version++;
        return true;
    }

    /// <summary>
    /// W4 structural guard only (RESERVED → ON_TRIP). Production trip start
    /// additionally requires the current assignment context
    /// (tripId + matchingRound + reservationId) plus Trip-side guards
    /// (W07/W10). This method verifies state shape only.
    /// </summary>
    public bool TryMarkOnTrip()
    {
        if (Status != DriverStatus.Reserved) return false;
        Status = DriverStatus.OnTrip;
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
