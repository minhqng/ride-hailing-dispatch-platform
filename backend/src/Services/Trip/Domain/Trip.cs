namespace Trip.Domain;

// Trip aggregate root: the authority boundary for one logical ride lifecycle
// (docs/01 §3.2). All state-changing behavior enters through intent operations;
// there are no public state setters and no public constructor that allows
// callers to fabricate arbitrary aggregate state.
//
// Slice-1 surface (W5 adds real lifecycle intent methods on top):
//   Create     — the one genuine production creation path.
//   Rehydrate  — persistence reconstruction; preserves Version, never bumps.
//   TransitionTo (private) — structural state guard + Version discipline that
//     W5 intent methods on this class will call after their own business
//     precondition checks. Private so no other production code can force an
//     arbitrary state; Trip.Tests exercises it through a test-only reflection
//     helper (no production test hook).
//
// Version discipline: application-managed long Version is BOTH the semantic
// aggregate revision and the EF optimistic-concurrency token (same field, by
// design). Creation is the first authoritative revision, so a new Trip starts
// at Version 1 (W3 mechanical rows at Version 0 predate domain authority).
// Exactly one successful authoritative mutation advances N -> N+1; reads,
// mapping, rehydration, failed validation, rejected terminal transitions and
// idempotent no-ops never change Version.
public sealed class Trip
{
    public Guid TripId { get; }

    public string RiderId { get; }

    public TripState State { get; private set; }

    public int MatchingRound { get; }

    public long Version { get; private set; }

    // Revision last persisted (or created) for this in-memory instance. Lets
    // the repository guard stale writes precisely: the writer's base must
    // still be current in the database. Internal: persistence mechanics, not
    // business meaning; business code reads Version only.
    internal long PersistedVersion { get; private set; }

    public GeoPoint Pickup { get; }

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
        DateTime updatedAtUtc)
    {
        TripId = tripId;
        RiderId = riderId;
        State = state;
        MatchingRound = matchingRound;
        Version = version;
        PersistedVersion = version;
        Pickup = pickup;
        Dropoff = dropoff;
        Fare = fare;
        CreatedAt = createdAtUtc;
        UpdatedAt = updatedAtUtc;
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
        DateTime createdAtUtc)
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

        var createdAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc);

        return new Trip(
            tripId, riderId, TripState.Matching, matchingRound: 0, version: 1,
            pickup, dropoff, fare, createdAt, createdAt);
    }

    // Persistence reconstruction of an existing authoritative Trip. Preserves
    // persisted Version/state/fare/timestamps exactly: no increment, no
    // creation-rule rerun. Corrupted persisted values fail closed.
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
        DateTime updatedAtUtc)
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

        if (version < 1)
        {
            throw new ArgumentOutOfRangeException(
                nameof(version), version, "Rehydrated authoritative Trip must have Version >= 1.");
        }

        return new Trip(
            tripId, riderId, state, matchingRound, version,
            pickup, dropoff, fare,
            DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            DateTime.SpecifyKind(updatedAtUtc, DateTimeKind.Utc));
    }

    // Structural state transition + Version discipline shared by all future
    // intent methods on this class. Enforces RHI-004 (terminal monotonicity)
    // and the N -> N+1 advancement invariant; nothing else. Private by design:
    // only intent methods declared on Trip may invoke this core, so arbitrary
    // same-assembly production code cannot force an arbitrary target state.
    // W5 methods add actor/assignment/payment/challenge preconditions before
    // calling this.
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
}
