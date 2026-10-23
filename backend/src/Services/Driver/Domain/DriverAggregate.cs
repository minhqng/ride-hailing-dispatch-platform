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

    /// <summary>
    /// Current reservation identity when <see cref="Status"/> is
    /// <see cref="DriverStatus.Reserved"/>. Null otherwise. W6 owns the
    /// reservation path; W4 structural <see cref="TryReserve()"/> leaves
    /// these null by construction.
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
    /// W6 fenced reservation guard (AVAILABLE → RESERVED with identity).
    /// Single coherent version source for the W6 write path: the caller
    /// hydrates at the locked-row version v, calls this exactly once, and
    /// persists the resulting v+1 — never a second separately computed
    /// increment. Returns false without mutation unless status is AVAILABLE
    /// and both identities are non-empty.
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
    /// W4 structural guard only (AVAILABLE → RESERVED). A production
    /// reservation additionally requires W06 OCC (expected-version
    /// conditional update) plus W06/W07 reservation identity
    /// (tripId + reservationId fencing, same-R replay, conflict vs unknown).
    /// This method provides none of that and must not be mistaken for
    /// ReserveDriver. Prefer <see cref="TryReserve(Guid, Guid)"/>.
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
    /// W7 fenced release guard (RESERVED(R,T) → AVAILABLE with exact
    /// identity). The ONLY production release transition for Slice 1:
    /// the caller proves the CURRENT row is RESERVED under exactly
    /// (reservationId, tripId), then this clears the current identity and
    /// increments once. Target state is always AVAILABLE — OFFLINE is
    /// reachable only via explicit <see cref="TryGoOffline"/> (docs/01 §3.1
    /// "according to policy"; Slice-1 policy freezes release → AVAILABLE
    /// because eligibility additionally requires fresh location, so an
    /// AVAILABLE row without a fresh sample is merely ineligible, never
    /// unsafe). Stale identity, empty identity or non-RESERVED status
    /// returns false without mutation.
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
