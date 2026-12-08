namespace Trip.Domain;

// Trip aggregate root: the authority boundary for one logical ride lifecycle
// (docs/01 §3.2). All state-changing behavior enters through intent operations;
// there are no public state setters and no public constructor that allows
// callers to fabricate arbitrary aggregate state.
//
// Surface:
//   Create     — the one genuine production creation path.
//   Rehydrate  — persistence reconstruction; preserves Version, never bumps.
//   TransitionTo (private) — structural state guard + Version discipline that
//     intent methods on this class call after their own business precondition
//     checks. Private so no other production code can force an arbitrary
//     state; Trip.Tests exercises it through a test-only reflection helper
//     (no production test hook).
//   W05 intent methods — StartMatching, RecordDriverReservation,
//     RecordDriverAccepted, RecordDriverArrived,
//     ReturnToMatchingAfterGuardedRelease, MarkPaymentAuthorized, StartTrip,
//     CompleteTrip, CancelBeforeStart, MarkMatchingFailed. Each validates ALL guards before mutating anything;
//     Applied advances N -> N+1, replay returns false without mutation, and
//     business rejections throw InvalidOperationException without mutation.
//   Sandbox intent — MarkOnlinePaid (first signed PAID wins; CANCELLED is rejected).
//   W11 rescue intents — StartRescue (DRIVER_ACCEPTED/READY_TO_START ->
//     RECOVERING, at most one per Trip) and ConcludeRescueRelease (conclusive
//     old-assignment cleanup -> MATCHING with MatchingRound + 1). The same
//     TripId and frozen fare survive; only the assignment/round changes.
//
// Version discipline: application-managed long Version is BOTH the semantic
// aggregate revision and the EF optimistic-concurrency token (same field, by
// design). Creation is the first authoritative revision, so a new Trip starts
// at Version 1 (W3 mechanical rows at Version 0 predate domain authority).
// Exactly one successful authoritative mutation advances N -> N+1; reads,
// mapping, rehydration, failed validation, rejected transitions and
// idempotent no-ops never change Version.
//
// Assignment ownership (docs/01 §1.4, §3.2; RHI-003/RHI-005/RHI-010):
//   Trip stores a reference (assignedDriverId, reservationId, matchingRound)
//   but never decides Driver availability. Driver Service is authoritative
//   for reservation truth; Trip only records an authoritative outcome under
//   the canonical (tripId, matchingRound, driverId, reservationId) fencing
//   context. AssignedDriverId and ReservationId are both null or both set;
//   a stale/different reservation never overwrites the current assignment.
//
// Payment ordering (docs/01 §3.2, §6.11; RHI-022): MarkPaymentAuthorized is
// legal from DRIVER_ACCEPTED or DRIVER_ARRIVED with the current assignment and
// a trusted operationKey supplied by the future Payment integration. Trip never
// invents Payment truth; it records the trusted result. StartTrip requires
// payment authorization (READY_TO_START, or DRIVER_ARRIVED after a late
// arrival) plus the current assignment. Pickup PIN
// verification arrives W12 and is NOT enforced here (explicit W12 dependency).
public sealed class Trip
{
    public Guid TripId { get; }

    public string RiderId { get; }

    public TripState State { get; private set; }

    // Advanced only by the conclusive Ride Rescue path (W11): the same Trip
    // continues in a newer replacement round after the old assignment cleanup
    // is confirmed. No other intent may change it.
    public int MatchingRound { get; private set; }

    // P0 rescue policy: at most one rescue cycle per Trip (docs/05A §15.4).
    public const int RescueLimit = 1;

    // Number of accepted ReportUnableToPickup rescue cycles. Persisted so the
    // P0 limit survives process death and redelivery.
    public int RescueCount { get; private set; }

    // W11 revocation hook for the (W12) current-assignment pickup challenge.
    // Ride Rescue invalidates the old pickup context before any replacement
    // Driver can become current; a fresh round opens a fresh context.
    public DateTime? PickupContextRevokedAt { get; private set; }

    // W12 current pickup challenge pointer; null when no current challenge.
    public Guid? CurrentPickupChallengeId { get; private set; }

    public long Version { get; private set; }
    public string? MatchingStage { get; private set; }
    public string? MatchingStatus { get; private set; }
    public long MatchingProgressVersion { get; private set; }

    public bool RecordMatchingProgress(int round, string stage, string status, long sourceVersion, DateTime now)
    {
        if (stage is not ("S0" or "S1" or "S2") ||
            status is not ("OPEN" or "EXHAUSTED" or "UNKNOWN" or "RESERVED") || sourceVersion < 1)
            throw new ArgumentException("Invalid matching progress.");
        if (round != MatchingRound || State != TripState.Matching || sourceVersion <= MatchingProgressVersion)
            return false;
        if (MatchingStage is not null && string.CompareOrdinal(stage, MatchingStage) < 0) return false;
        MatchingStage = stage;
        MatchingStatus = status;
        MatchingProgressVersion = sourceVersion;
        Version++;
        UpdatedAt = DateTime.SpecifyKind(now, DateTimeKind.Utc);
        return true;
    }

    // Current assignment reference. Both null (no assignment) or both set
    // (one active assignment, RHI-003). Retained after CANCELLED/COMPLETED/
    // MATCH_FAILED for cleanup evidence; cleared only by the guarded release
    // path that returns to MATCHING.
    public string? AssignedDriverId { get; private set; }

    public Guid? ReservationId { get; private set; }

    // Trip-side record of the trusted Payment authorization result. True only
    // after MarkPaymentAuthorized applied; never invented locally.
    public bool IsPaymentAuthorized { get; private set; }

    public string? PaymentOperationKey { get; private set; }

    // Rider-selected commercial contract (product parity). Legacy rows created
    // before these columns existed rehydrate as MOTORBIKE/CASH, which is the
    // only safe interpretation of the original fare policy.
    public string ServiceTier { get; }

    public string PaymentMethod { get; }

    // Canonical physical progress facts. ArrivedAt is set by the guarded
    // current-assignment arrival intent; CompletedAt by CompleteTrip. Legacy
    // terminal rows may have null CompletedAt and remain readable.
    public DateTime? ArrivedAt { get; private set; }

    public DateTime? CompletedAt { get; private set; }

    // Sandbox online-payment fact. The first PAID webhook for this Trip fixes
    // the timestamp and session id; later webhooks are idempotent no-ops and
    // can never overwrite them. A CANCELLED Trip is never marked online paid.
    public DateTime? OnlinePaidAt { get; private set; }

    public Guid? OnlinePaymentSessionId { get; private set; }

    // Persisted cause of a pre-start cancellation. Null for non-cancelled
    // Trips and for legacy CANCELLED rows created before this fact existed.
    public string? CancellationReason { get; private set; }

    // Revision last persisted (or created) for this in-memory instance. Lets
    // the repository guard stale writes precisely: the writer's base must
    // still be current in the database. Internal: persistence mechanics, not
    // business meaning; business code reads Version only.
    internal long PersistedVersion { get; private set; }

    public GeoPoint Pickup { get; }

    // Ordered pickup -> stops -> dropoff route. Empty for rides without
    // intermediate stops (including every legacy row).
    public IReadOnlyList<GeoPoint> Stops { get; }

    public GeoPoint Dropoff { get; }

    public FareSnapshot Fare { get; }

    public DateTime CreatedAt { get; }

    public DateTime UpdatedAt { get; private set; }

    private Trip(
        Guid tripId,
        string riderId,
        TripState state,
        int matchingRound,
        long version,
        GeoPoint pickup,
        GeoPoint dropoff,
        FareSnapshot fare,
        DateTime createdAtUtc,
        DateTime updatedAtUtc,
        string? assignedDriverId,
        Guid? reservationId,
        bool isPaymentAuthorized,
        string? paymentOperationKey,
        string? matchingStage = null, string? matchingStatus = null, long matchingProgressVersion = 0,
        int rescueCount = 0, DateTime? pickupContextRevokedAtUtc = null,
        string? cancellationReason = null, Guid? currentPickupChallengeId = null,
        string serviceTier = TripServiceTier.Default,
        string paymentMethod = TripPaymentMethod.Default,
        DateTime? arrivedAtUtc = null,
        DateTime? completedAtUtc = null,
        IReadOnlyList<GeoPoint>? stops = null,
        DateTime? onlinePaidAtUtc = null,
        Guid? onlinePaymentSessionId = null)
    {
        TripId = tripId;
        RiderId = riderId;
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
        PersistedVersion = version;
        Pickup = pickup;
        Stops = stops is null || stops.Count == 0
            ? Array.Empty<GeoPoint>()
            : Array.AsReadOnly(stops.ToArray());
        Dropoff = dropoff;
        Fare = fare;
        CreatedAt = createdAtUtc;
        UpdatedAt = updatedAtUtc;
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
        CancellationReason = cancellationReason;
        CurrentPickupChallengeId = currentPickupChallengeId;
        OnlinePaidAt = onlinePaidAtUtc is { } onlinePaid
            ? DateTime.SpecifyKind(onlinePaid, DateTimeKind.Utc)
            : null;
        OnlinePaymentSessionId = onlinePaymentSessionId;
    }

    // Called by the repository after a successful persist so a continued
    // in-memory instance (mutate -> save -> mutate -> save) guards on the
    // correct base without forcing a reload.
    internal void MarkPersisted()
    {
        PersistedVersion = Version;
    }

    // Genuine domain creation: establishes the initial authoritative Trip.
    // Establishes tripId, riderId, validated geo, frozen fare, MATCHING, the
    // canonical initial matching round (0) and Version 1. Establishes NO
    // driver assignment, reservation, payment truth, pickup challenge or saga.
    public static Trip Create(
        Guid tripId,
        string riderId,
        GeoPoint pickup,
        GeoPoint dropoff,
        FareSnapshot fare,
        DateTime createdAtUtc,
        string serviceTier = TripServiceTier.Default,
        string paymentMethod = TripPaymentMethod.Default,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        if (tripId == Guid.Empty)
        {
            throw new ArgumentException("Trip id must not be empty.", nameof(tripId));
        }

        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentNullException.ThrowIfNull(pickup);
        ArgumentNullException.ThrowIfNull(dropoff);
        ArgumentNullException.ThrowIfNull(fare);

        if (riderId.Length > 128)
        {
            throw new ArgumentException("Rider id must be at most 128 characters.", nameof(riderId));
        }

        if (!TripServiceTier.TryNormalize(serviceTier, out var normalizedTier))
        {
            throw new ArgumentException("Service tier is invalid.", nameof(serviceTier));
        }

        if (!TripPaymentMethod.TryNormalize(paymentMethod, out var normalizedPayment))
        {
            throw new ArgumentException("Payment method is invalid.", nameof(paymentMethod));
        }

        var createdAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc);
        var validatedStops = TripStops.Validate(stops, pickup, dropoff);

        return new Trip(
            tripId, riderId, TripState.Matching, matchingRound: 0, version: 1,
            pickup, dropoff, fare, createdAt, createdAt,
            assignedDriverId: null, reservationId: null,
            isPaymentAuthorized: false, paymentOperationKey: null,
            serviceTier: normalizedTier, paymentMethod: normalizedPayment,
            stops: validatedStops);
    }

    // Persistence reconstruction of an existing authoritative Trip. Preserves
    // persisted Version/state/assignment/payment/fare/timestamps exactly: no
    // increment, no creation-rule rerun. Corrupted persisted values fail closed.
    internal static Trip Rehydrate(
        Guid tripId,
        string riderId,
        TripState state,
        int matchingRound,
        long version,
        GeoPoint pickup,
        GeoPoint dropoff,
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
        string serviceTier = TripServiceTier.Default,
        string paymentMethod = TripPaymentMethod.Default,
        DateTime? arrivedAtUtc = null,
        DateTime? completedAtUtc = null,
        IReadOnlyList<GeoPoint>? stops = null,
        DateTime? onlinePaidAtUtc = null,
        Guid? onlinePaymentSessionId = null)
    {
        if (tripId == Guid.Empty)
        {
            throw new ArgumentException("Trip id must not be empty.", nameof(tripId));
        }

        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentNullException.ThrowIfNull(pickup);
        ArgumentNullException.ThrowIfNull(dropoff);
        ArgumentNullException.ThrowIfNull(fare);

        if (matchingRound < 0)
        {
            throw new ArgumentOutOfRangeException(
                nameof(matchingRound), matchingRound, "Matching round must not be negative.");
        }

        if (rescueCount < 0 || rescueCount > RescueLimit)
        {
            throw new ArgumentOutOfRangeException(
                nameof(rescueCount), rescueCount, "Persisted rescue count is outside the P0 limit.");
        }

        if (version < 1)
        {
            throw new ArgumentOutOfRangeException(
                nameof(version), version, "Rehydrated authoritative Trip must have Version >= 1.");
        }

        if ((matchingStage is null) != (matchingStatus is null) || matchingProgressVersion < 0 ||
            (matchingStage is not null && (matchingStage is not ("S0" or "S1" or "S2") ||
                matchingStatus is not ("OPEN" or "EXHAUSTED" or "UNKNOWN" or "RESERVED") || matchingProgressVersion < 1)))
            throw new ArgumentException("Persisted matching progress is corrupted.");

        ValidateAssignmentPair(assignedDriverId, reservationId);
        if (currentPickupChallengeId == Guid.Empty)
            throw new ArgumentException("Persisted pickup challenge id must not be empty.");
        if (currentPickupChallengeId is not null && (assignedDriverId is null || reservationId is null))
            throw new ArgumentException("Persisted pickup challenge requires a current assignment.");
        ValidatePaymentPair(isPaymentAuthorized, paymentOperationKey, assignedDriverId, reservationId,
            state, matchingRound, rescueCount);
        if (cancellationReason is not null &&
            (state != TripState.Cancelled || !TripCancellationReason.IsKnown(cancellationReason)))
            throw new ArgumentException("Persisted cancellation reason is corrupted.");
        if (!TripServiceTier.TryNormalize(serviceTier, out var normalizedTier))
            throw new ArgumentException("Persisted service tier is corrupted.");
        if (!TripPaymentMethod.TryNormalize(paymentMethod, out var normalizedPayment))
            throw new ArgumentException("Persisted payment method is corrupted.");
        if (completedAtUtc is not null && state != TripState.Completed)
            throw new ArgumentException("Persisted completion time requires COMPLETED state.");
        if (onlinePaymentSessionId == Guid.Empty)
            throw new ArgumentException("Persisted online payment session id must not be empty.");
        if ((onlinePaidAtUtc is null) != (onlinePaymentSessionId is null))
            throw new ArgumentException("Persisted online payment timestamp and session id must both be set or both be null.");
        if (onlinePaidAtUtc is not null && state == TripState.Cancelled)
            throw new ArgumentException("Persisted online payment time is incompatible with CANCELLED state.");
        if (arrivedAtUtc is not null &&
            state is TripState.Matching or TripState.DriverReserved or TripState.MatchFailed)
            throw new ArgumentException("Persisted arrival time is incompatible with the state.");

        var validatedStops = TripStops.Validate(stops, pickup, dropoff);

        return new Trip(
            tripId, riderId, state, matchingRound, version,
            pickup, dropoff, fare,
            DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            DateTime.SpecifyKind(updatedAtUtc, DateTimeKind.Utc),
            assignedDriverId, reservationId, isPaymentAuthorized, paymentOperationKey,
            matchingStage, matchingStatus, matchingProgressVersion,
            rescueCount, pickupContextRevokedAtUtc, cancellationReason, currentPickupChallengeId,
            normalizedTier, normalizedPayment, arrivedAtUtc, completedAtUtc, validatedStops,
            onlinePaidAtUtc, onlinePaymentSessionId);
    }

    // Structural state transition + Version discipline shared by all intent
    // methods on this class. Enforces RHI-004 (terminal monotonicity) and the
    // N -> N+1 advancement invariant; nothing else. Private by design: only
    // intent methods declared on Trip may invoke this core, so arbitrary
    // same-assembly production code cannot force an arbitrary target state.
    //
    // Same-state target is an idempotent canonical no-op: success without any
    // state or Version change (so duplicate delivery of the current state is
    // safe even for terminal states).
    private void TransitionTo(TripState target, DateTime nowUtc)
    {
        if (target == State)
        {
            return;
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                $"cannot transition to '{TripStateRules.ToCanonicalName(target)}' (RHI-004).");
        }

        State = target;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        Version++;
    }

    // W05-01a StartMatching readiness guard.
    //   Source: MATCHING. Target: MATCHING (no mutation).
    //   Required identities: none (TripId implicit).
    //   Replay: already MATCHING -> false, no Version change.
    //   Rejection: any non-MATCHING state (including terminal) throws without
    //     mutation. No compensation.
    // Rationale: Create establishes MATCHING; this method lets Matching/workflow
    // verify the Trip is still legally matchable before opening a round. It is
    // intentionally not a Version bump: readiness is a guard, not progress.
    public bool StartMatching(DateTime nowUtc)
    {
        _ = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Matching)
        {
            return false;
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot start matching (RHI-004).");
        }

        throw new InvalidOperationException(
            $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot start matching; " +
            "only MATCHING may start a matching attempt.");
    }

    // W12-01 pickup challenge pointer: one current challenge for the current
    // assignment. The challenge row owns state/attempts/expiry; this method
    // only binds the pointer and never bumps Version (the assignment
    // transition that created the context already did).
    public void AttachPickupChallenge(Guid challengeId)
    {
        if (challengeId == Guid.Empty)
            throw new ArgumentException("Pickup challenge id must not be empty.", nameof(challengeId));
        if (AssignedDriverId is null || ReservationId is null)
            throw new InvalidOperationException("A pickup challenge requires a current assignment.");
        if (TripStateRules.IsTerminal(State) || State is TripState.Matching or TripState.Recovering or TripState.InProgress)
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot attach a pickup challenge.");
        if (CurrentPickupChallengeId is not null)
            throw new InvalidOperationException("Trip already has a current pickup challenge.");
        CurrentPickupChallengeId = challengeId;
    }

    public void ClearPickupChallenge() => CurrentPickupChallengeId = null;

    // W05-01b/02 RecordDriverReservation: MATCHING -> DRIVER_RESERVED.
    //   Source: MATCHING with no current assignment.
    //   Required: driverId (1..128), reservationId (!= Empty),
    //     matchingRound == current round.
    //   Target: DRIVER_RESERVED with (driverId, reservationId) stored.
    //   Replay: already DRIVER_RESERVED with the SAME (driver, reservation,
    //     round) -> false, no mutation (RHI-006).
    //   Stale/illegal: terminal throws; non-MATCHING source throws; round
    //     mismatch throws (RHI-010); different reservation over a current
    //     assignment throws (RHI-003, never overwrite); empty identities throw
    //     ArgumentException. No mutation on any rejection.
    //   Version: Applied N -> N+1; replay/rejected N unchanged.
    public bool RecordDriverReservation(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot record a Driver reservation (RHI-004).");
        }

        if (State == TripState.DriverReserved)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "Trip already holds a current Driver assignment; a different reservation " +
                "cannot overwrite it without a legal guarded release (RHI-003).");
        }

        if (State != TripState.Matching)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot record a Driver " +
                "reservation; only MATCHING may reserve (RHI-010).");
        }

        if (AssignedDriverId is not null || ReservationId is not null)
        {
            throw new InvalidOperationException(
                "Trip in MATCHING unexpectedly holds an assignment; refusing to overwrite (RHI-003).");
        }

        if (matchingRound != MatchingRound)
        {
            throw new InvalidOperationException(
                $"Stale matching round {matchingRound} cannot reserve Trip in round {MatchingRound} (RHI-010).");
        }

        AssignedDriverId = driverId;
        ReservationId = reservationId;
        TransitionTo(TripState.DriverReserved, now);
        return true;
    }

    // W05-01c/02 RecordDriverAccepted: DRIVER_RESERVED -> DRIVER_ACCEPTED.
    //   Source: DRIVER_RESERVED.
    //   Required: (driverId, reservationId, round) must EQUAL the current
    //     assignment exactly (fencing context, docs/01 §1.4).
    //   Target: DRIVER_ACCEPTED, assignment retained.
    //   Replay: already DRIVER_ACCEPTED with SAME assignment -> false (RHI-006).
    //   Stale/illegal: terminal throws; non-RESERVED source throws; wrong
    //     driver / different reservation / stale round throw and never count
    //     as replay (RHI-028). No mutation on rejection.
    public bool RecordDriverAccepted(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.DriverAccepted)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "Acceptance from a different reservation cannot advance an already-accepted Trip; " +
                "it is not a replay (RHI-003/RHI-028).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot accept a Driver (RHI-004).");
        }

        if (State != TripState.DriverReserved)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot accept a Driver; " +
                "only DRIVER_RESERVED may accept.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Driver acceptance must reference the current assignment " +
                "(tripId, matchingRound, driverId, reservationId); stale or foreign " +
                "acceptance is rejected without mutation (RHI-010/RHI-028).");
        }

        TransitionTo(TripState.DriverAccepted, now);
        return true;
    }

    // W05-01d/02 ReturnToMatchingAfterGuardedRelease (covers 05A
    // RecordDriverRejected): DRIVER_RESERVED -> MATCHING.
    //   Source: DRIVER_RESERVED (reject/expiry path, docs/01 §6.7).
    //   Required: exact current assignment (driverId, reservationId, round).
    //     Caller must have completed the guarded Driver release for that exact
    //     reservation before calling; Trip records the conclusive outcome, it
    //     does not perform the release.
    //   Target: MATCHING with assignment CLEARED (same round, next candidate
    //     may be tried). Payment stays unauthorized.
    //   Replay: already MATCHING with NO assignment and round == current ->
    //     false (duplicate cleanup evidence, safe no-op).
    //   Stale/illegal: terminal throws; non-RESERVED source throws; mismatch
    //     throws (stale release cannot free a newer assignment, RHI-005).
    public bool ReturnToMatchingAfterGuardedRelease(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Matching)
        {
            if (AssignedDriverId is null && ReservationId is null && matchingRound == MatchingRound)
            {
                return false;
            }

            if (matchingRound != MatchingRound)
            {
                throw new InvalidOperationException(
                    $"Stale matching round {matchingRound} cannot mutate Trip in round {MatchingRound} (RHI-010).");
            }

            throw new InvalidOperationException(
                "Trip in MATCHING unexpectedly holds an assignment; refusing guarded release (RHI-003).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot return to matching (RHI-004).");
        }

        if (State != TripState.DriverReserved)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot return to matching; " +
                "only DRIVER_RESERVED may release back to MATCHING.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Guarded release must reference the exact current assignment; stale release " +
                "evidence cannot clear a newer assignment (RHI-005/RHI-010).");
        }

        AssignedDriverId = null;
        ReservationId = null;
        CurrentPickupChallengeId = null;
        ArrivedAt = null;
        TransitionTo(TripState.Matching, now);
        return true;
    }

    // Ordinary pre-acceptance release (docs/01 §6.7): a conclusive Driver
    // release for the exact current reservation before acceptance opens the
    // canonical next matching round. RESERVED is terminal in Matching, so
    // continuing the same round would violate docs/01 §3.7.
    //   Source: DRIVER_RESERVED with the exact current assignment.
    //   Target: MATCHING with NO assignment and MatchingRound + 1.
    //   Replay: MATCHING with no assignment at round + 1 -> false.
    //   Rejection: terminal/other source, foreign assignment, or a payment
    //     authorization (impossible before acceptance) throws without mutation.
    public bool ConcludePreAcceptanceRelease(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Matching)
        {
            // A release that arrives before its reserve is a safe no-op, but it
            // remains durable Driver evidence: the receipt's source version
            // fences the older reservation from reappearing.
            if (AssignedDriverId is null && ReservationId is null &&
                (MatchingRound == matchingRound || MatchingRound == matchingRound + 1))
                return false;
            throw new InvalidOperationException(
                "Pre-acceptance release does not match the current Trip matching state.");
        }

        if (TripStateRules.IsTerminal(State))
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot reopen matching (RHI-004).");

        if (State != TripState.DriverReserved || !IsCurrentAssignment(driverId, reservationId, matchingRound))
            throw new InvalidOperationException(
                "Only a conclusive release of the exact current pre-acceptance assignment may open the next round (RHI-005/RHI-028).");

        if (IsPaymentAuthorized)
            throw new InvalidOperationException(
                "A payment-authorized assignment cannot be replaced as a pre-acceptance release.");

        AssignedDriverId = null;
        ReservationId = null;
        CurrentPickupChallengeId = null;
        ArrivedAt = null;
        MatchingRound = matchingRound + 1;
        MatchingStage = null;
        MatchingStatus = null;
        MatchingProgressVersion = 0;
        TransitionTo(TripState.Matching, now);
        return true;
    }

    // P0 rescue policy: a replacement Driver released before acceptance means
    // no replacement remains. The Trip terminalizes with the explicit rescue
    // cancellation reason instead of opening an unbounded second rescue.
    //   Source: DRIVER_RESERVED in a rescue-origin round (RescueCount > 0).
    //   Target: CANCELLED with CancellationReason = RESCUE_NO_DRIVER.
    //   Replay: already CANCELLED for that reason -> false.
    public bool CancelAfterReplacementRelease(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Cancelled)
        {
            if (CancellationReason == TripCancellationReason.RescueNoDriver) return false;
            throw new InvalidOperationException(
                "A Trip cancelled for another reason cannot become RESCUE_NO_DRIVER.");
        }

        if (State == TripState.Matching)
        {
            // Release before its reserve: consume the exact evidence now and
            // let the later reserve apply the same release in one transaction.
            if (AssignedDriverId is null && ReservationId is null && MatchingRound == matchingRound)
                return false;
            throw new InvalidOperationException(
                "A replacement release does not match the current matching round.");
        }

        if (State != TripState.DriverReserved || RescueCount == 0 || MatchingRound == 0 ||
            !IsCurrentAssignment(driverId, reservationId, matchingRound))
            throw new InvalidOperationException(
                "A released replacement assignment may cancel only its exact rescue-origin round.");

        CancellationReason = TripCancellationReason.RescueNoDriver;
        TransitionTo(TripState.Cancelled, now);
        return true;
    }

    // Canonical Driver arrival fact for the current assignment.
    //   Sources: DRIVER_ACCEPTED (usual order) or READY_TO_START (a late
    //     arrival fact after payment authorization already advanced state).
    //   Target: DRIVER_ARRIVED with ArrivedAt set. Payment authorization is
    //     NOT required: arrival may precede payment. StartTrip still requires
    //     payment authorization, so this state cannot bypass RHI-022.
    //   Replay: already DRIVER_ARRIVED with the SAME assignment -> false.
    //   Rejection: terminal/other sources, stale or foreign assignment throw
    //     without mutation (RHI-010/RHI-028).
    public bool RecordDriverArrived(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.DriverArrived)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "Arrival from a different assignment cannot advance an arrived Trip (RHI-028).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot record arrival (RHI-004).");
        }

        if (State is not (TripState.DriverAccepted or TripState.ReadyToStart))
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot record arrival; " +
                "only DRIVER_ACCEPTED or READY_TO_START may become DRIVER_ARRIVED.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Arrival must reference the current assignment; stale or foreign arrival " +
                "is rejected without mutation (RHI-010/RHI-028).");
        }

        ArrivedAt = now;
        TransitionTo(TripState.DriverArrived, now);
        return true;
    }

    // W05-01e/02 MarkPaymentAuthorized: DRIVER_ACCEPTED/DRIVER_ARRIVED ->
    // READY_TO_START.
    //   Source: DRIVER_ACCEPTED with a current assignment.
    //   Required: current (driverId, reservationId, round) PLUS a trusted
    //     operationKey (non-empty, <=128) supplied by the future Payment
    //     integration. Trip never invents authorization.
    //   Target: READY_TO_START with IsPaymentAuthorized + key stored.
    //   Replay: already READY_TO_START with SAME assignment + SAME key ->
    //     false (RHI-006). Different key over an authorized Trip throws
    //     (never duplicate a logical charge).
    //   Stale/illegal: terminal throws; non-ACCEPTED source throws; assignment
    //     mismatch throws; empty key throws ArgumentException.
    public bool MarkPaymentAuthorized(
        string driverId,
        Guid reservationId,
        int matchingRound,
        string operationKey,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        ValidateOperationKey(operationKey);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.ReadyToStart ||
            (State == TripState.DriverArrived && IsPaymentAuthorized))
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound) &&
                string.Equals(PaymentOperationKey, operationKey, StringComparison.Ordinal))
            {
                return false;
            }

            throw new InvalidOperationException(
                "Payment authorization cannot overwrite the current authorized result with a " +
                "different assignment or operation identity (RHI-006).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot authorize payment (RHI-004).");
        }

        if (State is not (TripState.DriverAccepted or TripState.DriverArrived))
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot authorize payment; " +
                "only DRIVER_ACCEPTED or DRIVER_ARRIVED may become READY_TO_START.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Payment authorization must reference the current assignment; stale or foreign " +
                "authorization is rejected without mutation (RHI-010).");
        }

        if (IsPaymentAuthorized)
        {
            if (string.Equals(PaymentOperationKey, operationKey, StringComparison.Ordinal))
            {
                // Ride Rescue retains this Trip's single logical authorization.
                // The replacement assignment reuses that trusted result.
                TransitionTo(TripState.ReadyToStart, now);
                return true;
            }

            throw new InvalidOperationException(
                "Trip is already payment-authorized under a different operation identity; " +
                "refusing to overwrite (RHI-006).");
        }

        IsPaymentAuthorized = true;
        PaymentOperationKey = operationKey;
        TransitionTo(TripState.ReadyToStart, now);
        return true;
    }

    // W05-01f StartTrip: READY_TO_START -> IN_PROGRESS.
    //   Source: READY_TO_START. Requires current assignment + IsPaymentAuthorized.
    //   W12 dependency: current PickupChallenge VERIFIED is NOT checked here;
    //     W12 adds that gate. W05 enforces assignment + payment + state + actor
    //     match (actor == assigned Driver is enforced by the caller supplying
    //     the assignment; a wrong Driver fails the assignment match).
    //   Replay: already IN_PROGRESS with SAME assignment -> false (RHI-006).
    //   Rejection: DRIVER_ACCEPTED without authorization throws (payment
    //     prerequisite); any other source throws; mismatch throws; terminal
    //     throws. No mutation on rejection (RHI-022).
    public bool StartTrip(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.InProgress)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "StartTrip from a different assignment cannot advance an in-progress Trip (RHI-028).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot start (RHI-004).");
        }

        if (State is not (TripState.ReadyToStart or TripState.DriverArrived))
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot start; " +
                "only READY_TO_START or a payment-authorized DRIVER_ARRIVED may start " +
                "(RHI-022: payment authorization prerequisite).");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "StartTrip must reference the current assignment; stale or foreign start " +
                "is rejected without mutation (RHI-010/RHI-028).");
        }

        if (!IsPaymentAuthorized)
        {
            throw new InvalidOperationException(
                "StartTrip requires payment authorization; starting before authorization is " +
                "rejected without mutation (RHI-022).");
        }

        TransitionTo(TripState.InProgress, now);
        return true;
    }

    // W05-01g CompleteTrip: IN_PROGRESS -> COMPLETED.
    //   Source: IN_PROGRESS. Requires current assignment.
    //   Target: COMPLETED terminal. Downstream Driver completion + Payment
    //     capture are forward-recovery intents, not rollbacks (RHI-023).
    //   Replay: already COMPLETED with SAME assignment -> false (RHI-004
    //     same-state no-op, RHI-006).
    //   Rejection: terminal different throws; non-IN_PROGRESS throws;
    //     mismatch throws. CompleteTrip before legal start is rejected.
    public bool CompleteTrip(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Completed)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "Terminal Trip COMPLETED cannot be completed under a different assignment (RHI-004).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot complete (RHI-004).");
        }

        if (State != TripState.InProgress)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot complete; " +
                "only IN_PROGRESS may complete.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "CompleteTrip must reference the current assignment; stale completion " +
                "is rejected without mutation (RHI-028).");
        }

        CompletedAt = now;
        TransitionTo(TripState.Completed, now);
        return true;
    }

    // Sandbox online payment: records the first PAID webhook for this Trip.
    //   Sources: every non-CANCELLED state (the fare may be paid before or after
    //     physical completion in the demo flow).
    //   Target: same lifecycle state; OnlinePaidAt + OnlinePaymentSessionId set.
    //   Replay: already online-paid -> false without mutation; the first
    //     timestamp/session id is immutable and never overwritten.
    //   Rejection: CANCELLED throws without mutation; an empty session id throws.
    public bool MarkOnlinePaid(Guid sessionId, DateTime nowUtc)
    {
        if (sessionId == Guid.Empty)
            throw new ArgumentException("Online payment session id must not be empty.", nameof(sessionId));
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Cancelled)
            throw new InvalidOperationException("A cancelled Trip cannot be marked online paid.");

        if (OnlinePaidAt is not null) return false;

        OnlinePaidAt = TruncateToMicrosecond(now);
        OnlinePaymentSessionId = sessionId;
        UpdatedAt = now;
        Version++;
        return true;
    }

    private static DateTime TruncateToMicrosecond(DateTime value)
    {
        var ticks = value.Ticks - value.Ticks % TimeSpan.TicksPerMicrosecond;
        return new DateTime(ticks, DateTimeKind.Utc);
    }

    // W05-01h CancelBeforeStart: pre-start terminal cancellation.
    //   Sources: MATCHING, DRIVER_RESERVED, DRIVER_ACCEPTED, READY_TO_START, RECOVERING.
    //   Target: CANCELLED terminal. Assignment RETAINED for exact cleanup
    //     (never erased before the later workflow can reference it, §11 W07
    //     theory). Returns the smallest explicit compensation intent:
    //     DriverReleaseNeeded when an assignment is retained, PaymentVoidNeeded
    //     when payment was authorized. Neither release nor void is performed
    //     here — the intent must be consumed by later authorized workflow code.
    //   Replay: already CANCELLED -> Applied=false with intent re-describing
    //     the retained assignment (safe retried cleanup, still fenced).
    //   Rejection: IN_PROGRESS/terminal-different throw; StartTrip
    //     is the point of no return. No mutation on rejection.
    public TripCancelOutcome CancelBeforeStart(DateTime nowUtc)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Cancelled)
        {
            return new TripCancelOutcome(Applied: false, Compensation: BuildCompensationIntent());
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot be cancelled (RHI-004).");
        }

        if (State is not (TripState.Matching or TripState.DriverReserved or TripState.DriverAccepted or
            TripState.DriverArrived or TripState.ReadyToStart or TripState.Recovering))
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot be cancelled " +
                "before start; cancellation is legal only pre-start.");
        }

        CancellationReason = TripCancellationReason.RiderCancelled;
        TransitionTo(TripState.Cancelled, now);
        return new TripCancelOutcome(Applied: true, Compensation: BuildCompensationIntent());
    }

    // W05-01i MarkMatchingFailed: MATCHING -> MATCH_FAILED.
    //   Source: MATCHING with NO assignment (exhausted S0/S1/S2, NO_DRIVER).
    //   Target: MATCH_FAILED terminal. No compensation.
    //   Replay: already MATCH_FAILED -> false.
    //   Rejection: any source with a current assignment throws (failure cannot
    //     regress a legitimately reserved/accepted Trip); non-MATCHING throws;
    //     terminal-different throws.
    public bool MarkMatchingFailed(DateTime nowUtc)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.MatchFailed)
        {
            return false;
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot mark matching failed (RHI-004).");
        }

        if (State != TripState.Matching)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot mark matching failed; " +
                "only MATCHING may fail when no Driver is found.");
        }

        if (AssignedDriverId is not null || ReservationId is not null)
        {
            throw new InvalidOperationException(
                "Matching failure cannot regress a Trip that already holds a current assignment (RHI-010).");
        }

        TransitionTo(TripState.MatchFailed, now);
        return true;
    }

    // W11 Ride Rescue: ReportUnableToPickup accepted for the current Driver.
    //   Sources: DRIVER_ACCEPTED, READY_TO_START (pre-start only).
    //   Required: exact current assignment (driverId, reservationId, round);
    //     RescueCount < RescueLimit (P0 maximum one rescue cycle).
    //   Target: RECOVERING NONTERMINAL with the old assignment RETAINED until
    //     its cleanup is conclusively confirmed. MatchingRound does NOT change
    //     here; the replacement round opens only after conclusive cleanup.
    //   Side effects: RescueCount++ and the W12 pickup-context revocation hook
    //     fires now so the old challenge can never verify/start this Trip.
    //   Replay: already RECOVERING with the SAME current assignment -> false.
    //   Rejection: terminal/IN_PROGRESS/other sources throw; foreign or stale
    //     assignment throws; the rescue limit throws. No mutation on rejection.
    public bool StartRescue(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Recovering)
        {
            if (IsCurrentAssignment(driverId, reservationId, matchingRound))
            {
                return false;
            }

            throw new InvalidOperationException(
                "A different assignment cannot replace the recovering assignment (RHI-005).");
        }

        if (TripStateRules.IsTerminal(State))
        {
            throw new InvalidOperationException(
                $"Terminal Trip in state '{TripStateRules.ToCanonicalName(State)}' " +
                "cannot enter recovery (RHI-004).");
        }

        if (State is not (TripState.DriverAccepted or TripState.DriverArrived or TripState.ReadyToStart))
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' cannot report unable-to-pickup; " +
                "rescue is legal only from DRIVER_ACCEPTED, DRIVER_ARRIVED or READY_TO_START before start.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Only the current assigned Driver, reservation and matching round may report " +
                "unable-to-pickup; stale or foreign rescue is rejected without mutation (RHI-028).");
        }

        if (RescueCount >= RescueLimit)
        {
            throw new TripRescueLimitReachedException(TripId, RescueCount, RescueLimit);
        }

        RescueCount++;
        PickupContextRevokedAt = now;
        CurrentPickupChallengeId = null;
        TransitionTo(TripState.Recovering, now);
        return true;
    }

    // A PaymentAuthorized fact can arrive while the Trip is RECOVERING because
    // the original Driver acceptance and Ride Rescue may race. Record that
    // trusted Trip-level result without making the old assignment startable.
    public bool RecordRescuePaymentAuthorization(
        string driverId,
        Guid reservationId,
        int matchingRound,
        string operationKey,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        ValidateOperationKey(operationKey);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State != TripState.Recovering || !IsCurrentAssignment(driverId, reservationId, matchingRound))
            throw new InvalidOperationException("Rescue authorization must match the exact retained assignment.");
        if (IsPaymentAuthorized)
        {
            if (string.Equals(PaymentOperationKey, operationKey, StringComparison.Ordinal)) return false;
            throw new InvalidOperationException("A different Payment authorization already belongs to this Trip.");
        }

        IsPaymentAuthorized = true;
        PaymentOperationKey = operationKey;
        Version++;
        UpdatedAt = now;
        return true;
    }

    // A definitive authorization failure during rescue makes this same Trip
    // unusable for the replacement Driver. The old reservation must already
    // be conclusively released before the workflow calls this terminal intent.
    public bool FailRescueAfterPaymentFailure(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State != TripState.Recovering || !IsCurrentAssignment(driverId, reservationId, matchingRound))
            throw new InvalidOperationException("Failed rescue authorization must match the exact retained assignment.");
        if (IsPaymentAuthorized)
            throw new InvalidOperationException("A successful authorization cannot be failed by another result.");

        CancellationReason = TripCancellationReason.AuthorizationFailedDuringRescue;
        TransitionTo(TripState.Cancelled, now);
        return true;
    }

    // W11 terminal Rescue outcome (docs/01 §3.2/§6.9): the replacement round
    // exhausted matching with no Driver. The Trip is CANCELLED with an explicit
    // RESCUE_NO_DRIVER reason instead of MATCH_FAILED, so the retained Trip-level
    // authorization is compensated by the normal cancellation workflow rather
    // than left dangling on a terminal MatchFailed row.
    //   Source: MATCHING replacement round (RescueCount > 0, MatchingRound > 0)
    //     with no current assignment.
    //   Target: CANCELLED terminal with CancellationReason = RESCUE_NO_DRIVER.
    //   Replay: already CANCELLED with the same reason -> false without mutation.
    //   Rejection: any other state/lineage throws without mutation.
    public bool CancelAfterRescueNoDriver(DateTime nowUtc)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Cancelled)
        {
            if (CancellationReason == TripCancellationReason.RescueNoDriver) return false;
            throw new InvalidOperationException(
                "A Trip cancelled for another reason cannot become RESCUE_NO_DRIVER.");
        }

        if (State != TripState.Matching || RescueCount == 0 || MatchingRound == 0 ||
            AssignedDriverId is not null || ReservationId is not null)
        {
            throw new InvalidOperationException(
                "RESCUE_NO_DRIVER is legal only when a replacement matching round ends with " +
                "no current assignment.");
        }

        CancellationReason = TripCancellationReason.RescueNoDriver;
        TransitionTo(TripState.Cancelled, now);
        return true;
    }

    // W11 conclusive old-assignment cleanup: RECOVERING -> MATCHING (round + 1).
    //   Source: RECOVERING with the exact retained old assignment.
    //   Required: (driverId, reservationId, matchingRound) equal the retained
    //     assignment evidence AND the Driver release for that exact identity is
    //     conclusive (the workflow only calls this after confirmation).
    //   Target: MATCHING with NO assignment, MatchingRound + 1, fresh matching
    //     progress, while retaining any trusted Trip-level authorization for
    //     the replacement assignment,
    //     pickup-context revocation cleared for the new round. Same TripId and
    //     the same frozen fare snapshot.
    //   Replay: MATCHING with no assignment at round + 1 -> false.
    //   Rejection: non-RECOVERING source (other than the replay) or mismatched
    //     identity throws without mutation; UNKNOWN cleanup never reaches here.
    public bool ConcludeRescueRelease(
        string driverId,
        Guid reservationId,
        int matchingRound,
        DateTime nowUtc)
    {
        ValidateDriverId(driverId);
        ValidateReservationId(reservationId);
        ValidateMatchingRound(matchingRound);
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (State == TripState.Matching)
        {
            if (AssignedDriverId is null && ReservationId is null && MatchingRound == matchingRound + 1)
            {
                return false;
            }

            throw new InvalidOperationException(
                "Conclusive rescue cleanup does not match the current Trip matching state.");
        }

        if (State != TripState.Recovering)
        {
            throw new InvalidOperationException(
                $"Trip in state '{TripStateRules.ToCanonicalName(State)}' has no rescue cleanup to conclude.");
        }

        if (!IsCurrentAssignment(driverId, reservationId, matchingRound))
        {
            throw new InvalidOperationException(
                "Rescue cleanup must reference the exact retained old assignment; a stale or " +
                "foreign confirmation cannot open a newer matching round (RHI-005/RHI-028).");
        }

        AssignedDriverId = null;
        ReservationId = null;
        CurrentPickupChallengeId = null;
        ArrivedAt = null;
        MatchingRound = matchingRound + 1;
        MatchingStage = null;
        MatchingStatus = null;
        MatchingProgressVersion = 0;
        PickupContextRevokedAt = null;
        TransitionTo(TripState.Matching, now);
        return true;
    }

    private bool IsCurrentAssignment(string driverId, Guid reservationId, int matchingRound) =>
        string.Equals(AssignedDriverId, driverId, StringComparison.Ordinal) &&
        ReservationId == reservationId &&
        MatchingRound == matchingRound;

    private TripCompensationIntent BuildCompensationIntent()
    {
        var releaseNeeded = AssignedDriverId is not null && ReservationId is not null;
        if (!releaseNeeded && !IsPaymentAuthorized)
        {
            return TripCompensationIntent.None;
        }

        return new TripCompensationIntent(
            DriverReleaseNeeded: releaseNeeded,
            DriverId: AssignedDriverId,
            ReservationId: ReservationId,
            PaymentVoidNeeded: IsPaymentAuthorized,
            PaymentOperationKey: IsPaymentAuthorized ? PaymentOperationKey : null);
    }

    private static void ValidateDriverId(string driverId)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);
        if (driverId.Length > 128)
        {
            throw new ArgumentException("Driver id must be at most 128 characters.", nameof(driverId));
        }
    }

    private static void ValidateReservationId(Guid reservationId)
    {
        if (reservationId == Guid.Empty)
        {
            throw new ArgumentException("Reservation id must not be empty.", nameof(reservationId));
        }
    }

    private static void ValidateMatchingRound(int matchingRound)
    {
        if (matchingRound < 0)
        {
            throw new ArgumentOutOfRangeException(
                nameof(matchingRound), matchingRound, "Matching round must not be negative.");
        }
    }

    private static void ValidateOperationKey(string operationKey)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(operationKey);
        if (operationKey.Length > 128)
        {
            throw new ArgumentException("Operation key must be at most 128 characters.", nameof(operationKey));
        }
    }

    private static void ValidateAssignmentPair(string? driverId, Guid? reservationId)
    {
        if (driverId is null && reservationId is null)
        {
            return;
        }

        if (driverId is null || reservationId is null)
        {
            throw new ArgumentException("Assignment must have both driver and reservation or neither.");
        }

        if (string.IsNullOrWhiteSpace(driverId) || driverId.Length > 128)
        {
            throw new ArgumentException("Persisted assigned driver id is corrupted.");
        }

        if (reservationId == Guid.Empty)
        {
            throw new ArgumentException("Persisted reservation id is corrupted.");
        }
    }

    private static void ValidatePaymentPair(
        bool isAuthorized, string? operationKey, string? driverId, Guid? reservationId,
        TripState state, int matchingRound, int rescueCount)
    {
        if (!isAuthorized && operationKey is null)
        {
            return;
        }

        if (!isAuthorized)
        {
            throw new ArgumentException("Persisted payment state is corrupted (key without authorization).");
        }

        if (string.IsNullOrWhiteSpace(operationKey) || operationKey.Length > 128)
        {
            throw new ArgumentException("Persisted payment operation key is corrupted.");
        }

        if (driverId is null || reservationId is null)
        {
            // A successful Trip-level authorization survives Ride Rescue. Once
            // exact old-assignment cleanup opens the next round, MATCHING has
            // no current assignment yet, but the same payment effect remains
            // authoritative for the unchanged Trip/Fare. Cancelling during that
            // replacement matching keeps the same retained authorization until
            // its void is confirmed, so the terminal state must rehydrate too.
            // MATCH_FAILED is accepted for defence in depth: the W11 terminal
            // no-replacement path now cancels as RESCUE_NO_DRIVER, but a legacy
            // or externally-created MATCH_FAILED row with retained authority must
            // never become unreadable/unrecoverable.
            if (driverId is null && reservationId is null &&
                state is (TripState.Matching or TripState.Cancelled or TripState.MatchFailed) &&
                rescueCount > 0 && matchingRound > 0)
                return;

            throw new ArgumentException("Persisted payment authorization without an assignment is corrupted.");
        }
    }
}
