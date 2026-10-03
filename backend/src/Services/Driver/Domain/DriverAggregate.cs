namespace Driver.Domain;

/// <summary>
/// Pure Driver aggregate for W04 (B-W04-01).
/// Domain state guards only. No DB/OCC/fencing — those arrive W06/W07.
/// Version increments on every legal transition; illegal transitions rejected.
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

    public bool TryReserve()
    {
        // Domain guard only (AVAILABLE → RESERVED). DB OCC + identity fencing arrive W06/W07.
        if (Status != DriverStatus.Available) return false;
        Status = DriverStatus.Reserved;
        Version++;
        return true;
    }

    public bool TryRelease(bool goOffline = false)
    {
        if (Status != DriverStatus.Reserved) return false;
        Status = goOffline ? DriverStatus.Offline : DriverStatus.Available;
        Version++;
        return true;
    }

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
