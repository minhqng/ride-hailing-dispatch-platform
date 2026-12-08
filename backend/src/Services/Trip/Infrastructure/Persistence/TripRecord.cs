using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// W3 mechanical persistence record for one logical ride lifecycle.
//
// This is NOT the W4 Trip aggregate: it carries identity + a canonical state
// marker and performs no transition validation. W4 will introduce the domain
// aggregate (transition methods, FareSnapshot, idempotency) and may add
// columns via additive migrations; this row shape must survive that.
//
// Deliberately deferred to W4+: fare snapshot, assignment reference
// (assigned driver / reservation), pickup verification, saga/outbox rows.
// See docs/01 §3.2 for the full conceptual aggregate this row will grow into.
public sealed class TripRecord
{
    public Guid TripId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    // Canonical Trip state marker (e.g. MATCHING). Stored as text; the legal
    // transition vocabulary belongs to the W4 domain aggregate, so W3 applies
    // no CHECK constraint that would freeze that vocabulary prematurely.
    public string State { get; private set; } = string.Empty;

    public int MatchingRound { get; private set; }

    // Optimistic-concurrency token for future guarded mutations
    // (docs/02 §12.3). W4 owns increment discipline.
    public long Version { get; private set; }
    public string? MatchingStage { get; private set; }
    public string? MatchingStatus { get; private set; }
    public long MatchingProgressVersion { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    // Slice-1 authority fields (W4): validated server-side coordinates and the
    // frozen FareSnapshot. Nullable as a migration bridge: W3 mechanical rows
    // predate domain authority and carry no geo/fare facts. New production
    // Trips always populate every field; the repository refuses to rehydrate
    // a legacy row as an authoritative aggregate (fail closed) instead of
    // inventing sentinel business values such as 0,0 or zero fare.
    public double? PickupLatitude { get; private set; }

    public double? PickupLongitude { get; private set; }

    public double? DropoffLatitude { get; private set; }

    public double? DropoffLongitude { get; private set; }

    // Ordered intermediate stops as jsonb (null/empty for rides without
    // stops, including every pre-multi-stop row).
    public string? Stops { get; private set; }

    public long? FareAmountMinor { get; private set; }

    public string? FareCurrency { get; private set; }

    public string? FarePriceVersion { get; private set; }

    public DateTime? FareFrozenAt { get; private set; }

    // p1-v1 additive fare snapshot. Zero/null for legacy p0-v1 rows; readers
    // use FareSnapshot.HasBreakdown to choose the explicit legacy projection.
    public double? FareDistanceMeters { get; private set; }

    public double? FareDurationSeconds { get; private set; }

    public string? FareDistanceSource { get; private set; }

    public string? FareRouteHash { get; private set; }

    public long? FareBaseMinor { get; private set; }

    public long? FareDistanceMinor { get; private set; }

    public long? FareTimeMinor { get; private set; }

    public long? FareBookingMinor { get; private set; }

    public long? FareTollMinor { get; private set; }

    public long? FareParkingMinor { get; private set; }

    public long? FareWaitingMinor { get; private set; }

    public long? FareSubtotalMinor { get; private set; }

    public long? FareMinFareAdjustmentMinor { get; private set; }

    public long? FareSurgeMinor { get; private set; }

    public int? FareSurgeBps { get; private set; }

    public string? PromoCode { get; private set; }

    public long? FarePromoDiscountMinor { get; private set; }

    public string? FareMembershipTier { get; private set; }

    public long? FareMembershipDiscountMinor { get; private set; }

    public long? FareTaxMinor { get; private set; }

    public string? FareTaxMode { get; private set; }

    public long? FareCommissionMinor { get; private set; }

    public long? FareDriverNetMinor { get; private set; }

    // W05 assignment/payment reference (docs/01 §1.4, §3.2). Both driver and
    // reservation are null (no assignment) or both set (one active assignment,
    // RHI-003). Retained after terminal states for exact cleanup evidence;
    // cleared only by the guarded release path. Payment fields record the
    // trusted authorization result, never invented locally.
    public string? AssignedDriverId { get; private set; }

    public Guid? ReservationId { get; private set; }

    public bool IsPaymentAuthorized { get; private set; }

    public string? PaymentOperationKey { get; private set; }

    // Rider-selected commercial contract. Defaults preserve pre-parity rows.
    public string ServiceTier { get; private set; } = "MOTORBIKE";

    public string PaymentMethod { get; private set; } = "CASH";

    // Canonical physical progress facts. Nullable for legacy rows.
    public DateTime? ArrivedAt { get; private set; }

    public DateTime? CompletedAt { get; private set; }

    // Persisted cause of a pre-start cancellation (W11 RESCUE_NO_DRIVER or
    // Rider cancellation). Null for non-cancelled and legacy rows.
    public string? CancellationReason { get; private set; }

    // Driver attestation that the frozen fare was collected in cash. Written
    // atomically with the durable cash_collections fact; a retry never replaces
    // the first timestamp (the attestation is the money truth).
    public DateTime? CashCollectedAt { get; private set; }

    public string? CashCollectedBy { get; private set; }

    // Sandbox online-payment fact. Both columns are null until the first signed
    // PAID webhook; the first timestamp and session id are immutable.
    public DateTime? OnlinePaidAt { get; private set; }

    public Guid? OnlinePaymentSessionId { get; private set; }

    // W11 Ride Rescue lineage. RescueCount enforces the P0 one-cycle limit
    // across process death; PickupContextRevokedAt is the revocation hook for
    // the W12 pickup challenge of a superseded assignment.
    public int RescueCount { get; private set; }

    public DateTime? PickupContextRevokedAt { get; private set; }

    // W12 current pickup challenge pointer; null when no current challenge.
    public Guid? CurrentPickupChallengeId { get; private set; }

    // EF Core materialization only.
    private TripRecord()
    {
    }

    internal void ApplyAuthoritySnapshot(
        string state,
        int matchingRound,
        long version,
        double pickupLatitude,
        double pickupLongitude,
        double dropoffLatitude,
        double dropoffLongitude,
        FareSnapshot fare,
        DateTime updatedAtUtc,
        string? assignedDriverId = null,
        Guid? reservationId = null,
        bool isPaymentAuthorized = false,
        string? paymentOperationKey = null,
        string? matchingStage = null, string? matchingStatus = null, long matchingProgressVersion = 0,
        int rescueCount = 0, DateTime? pickupContextRevokedAtUtc = null,
        string? cancellationReason = null, Guid? currentPickupChallengeId = null,
        string serviceTier = "MOTORBIKE", string paymentMethod = "CASH",
        DateTime? arrivedAtUtc = null, DateTime? completedAtUtc = null,
        string? stopsJson = null,
        DateTime? onlinePaidAtUtc = null, Guid? onlinePaymentSessionId = null)
    {
        ArgumentNullException.ThrowIfNull(fare);

        State = state;
        ServiceTier = serviceTier;
        PaymentMethod = paymentMethod;
        ArrivedAt = arrivedAtUtc is { } arrived
            ? DateTime.SpecifyKind(arrived, DateTimeKind.Utc)
            : null;
        CompletedAt = completedAtUtc is { } completed
            ? DateTime.SpecifyKind(completed, DateTimeKind.Utc)
            : null;
        MatchingRound = matchingRound;
        Version = version;
        PickupLatitude = pickupLatitude;
        PickupLongitude = pickupLongitude;
        DropoffLatitude = dropoffLatitude;
        DropoffLongitude = dropoffLongitude;
        Stops = stopsJson;
        FareAmountMinor = fare.AmountMinor;
        FareCurrency = fare.Currency;
        FarePriceVersion = fare.PriceVersion;
        FareFrozenAt = DateTime.SpecifyKind(fare.FrozenAt, DateTimeKind.Utc);
        FareDistanceMeters = fare.DistanceMeters;
        FareDurationSeconds = fare.DurationSeconds;
        FareDistanceSource = fare.DistanceSource;
        FareRouteHash = fare.RouteHash;
        FareBaseMinor = fare.BaseMinor;
        FareDistanceMinor = fare.DistanceMinor;
        FareTimeMinor = fare.TimeMinor;
        FareBookingMinor = fare.BookingMinor;
        FareTollMinor = fare.TollMinor;
        FareParkingMinor = fare.ParkingMinor;
        FareWaitingMinor = fare.WaitingMinor;
        FareSubtotalMinor = fare.SubtotalMinor;
        FareMinFareAdjustmentMinor = fare.MinFareAdjustmentMinor;
        FareSurgeMinor = fare.SurgeMinor;
        FareSurgeBps = fare.SurgeBps;
        PromoCode = fare.PromoCode;
        FarePromoDiscountMinor = fare.PromoDiscountMinor;
        FareMembershipTier = fare.MembershipTier;
        FareMembershipDiscountMinor = fare.MembershipDiscountMinor;
        FareTaxMinor = fare.TaxMinor;
        FareTaxMode = fare.TaxMode;
        FareCommissionMinor = fare.CommissionMinor;
        FareDriverNetMinor = fare.DriverNetMinor;
        UpdatedAt = DateTime.SpecifyKind(updatedAtUtc, DateTimeKind.Utc);
        AssignedDriverId = assignedDriverId;
        ReservationId = reservationId;
        IsPaymentAuthorized = isPaymentAuthorized;
        PaymentOperationKey = paymentOperationKey;
        MatchingStage = matchingStage;
        MatchingStatus = matchingStatus;
        MatchingProgressVersion = matchingProgressVersion;
        RescueCount = rescueCount;
        PickupContextRevokedAt = pickupContextRevokedAtUtc is { } revoked
            ? DateTime.SpecifyKind(revoked, DateTimeKind.Utc)
            : null;
        CurrentPickupChallengeId = currentPickupChallengeId;
        CancellationReason = cancellationReason;
        OnlinePaidAt = onlinePaidAtUtc is { } onlinePaid
            ? DateTime.SpecifyKind(onlinePaid, DateTimeKind.Utc)
            : null;
        OnlinePaymentSessionId = onlinePaymentSessionId;
    }

    // First attestation wins: the timestamp and driver are immutable so an
    // idempotent retry observes exactly the fact the first call committed.
    internal void MarkCashCollected(string driverId, DateTime collectedAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);
        if (CashCollectedAt is not null) return;

        CashCollectedAt = DateTime.SpecifyKind(collectedAtUtc, DateTimeKind.Utc);
        CashCollectedBy = driverId;
    }

    // First online-payment attestation wins; the timestamp/session are immutable.
    internal void MarkOnlinePaid(Guid sessionId, DateTime paidAtUtc)
    {
        if (sessionId == Guid.Empty)
            throw new ArgumentException("Session id must not be empty.", nameof(sessionId));
        if (OnlinePaidAt is not null) return;

        OnlinePaidAt = DateTime.SpecifyKind(paidAtUtc, DateTimeKind.Utc);
        OnlinePaymentSessionId = sessionId;
    }

    internal static TripRecord CreateAuthoritative(
        Guid tripId,
        string riderId,
        string state,
        int matchingRound,
        long version,
        double pickupLatitude,
        double pickupLongitude,
        double dropoffLatitude,
        double dropoffLongitude,
        FareSnapshot fare,
        DateTime createdAtUtc,
        DateTime updatedAtUtc,
        string? assignedDriverId = null,
        Guid? reservationId = null,
        bool isPaymentAuthorized = false,
        string? paymentOperationKey = null,
        string? matchingStage = null, string? matchingStatus = null, long matchingProgressVersion = 0,
        int rescueCount = 0, DateTime? pickupContextRevokedAtUtc = null,
        string? cancellationReason = null, Guid? currentPickupChallengeId = null,
        string serviceTier = "MOTORBIKE", string paymentMethod = "CASH",
        DateTime? arrivedAtUtc = null, DateTime? completedAtUtc = null,
        string? stopsJson = null,
        DateTime? onlinePaidAtUtc = null, Guid? onlinePaymentSessionId = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(state);
        ArgumentNullException.ThrowIfNull(fare);

        var record = new TripRecord
        {
            TripId = tripId,
            RiderId = riderId,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };

        record.ApplyAuthoritySnapshot(
            state, matchingRound, version,
            pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude,
            fare, updatedAtUtc,
            assignedDriverId, reservationId, isPaymentAuthorized, paymentOperationKey,
            matchingStage, matchingStatus, matchingProgressVersion,
            rescueCount, pickupContextRevokedAtUtc, cancellationReason, currentPickupChallengeId,
            serviceTier, paymentMethod, arrivedAtUtc, completedAtUtc, stopsJson,
            onlinePaidAtUtc, onlinePaymentSessionId);

        return record;
    }

    // Legacy W3 mechanical factory: internal migration bridge only. It builds a
    // Version-0 row with nullable Slice-1 authority fields, so it must never be
    // a public production construction path: authoritative creation goes
    // through Trip.Create + TripMapper.CreateAuthoritative. Internal visibility
    // keeps it usable for lower-stack regression tests over pre-authority rows.
    internal static TripRecord Create(Guid tripId, string riderId, string state, DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(state);

        return new TripRecord
        {
            TripId = tripId,
            RiderId = riderId,
            State = state,
            MatchingRound = 0,
            Version = 0,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            UpdatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}
