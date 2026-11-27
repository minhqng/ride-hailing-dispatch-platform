namespace Trip.Domain;

// Canonical Trip lifecycle vocabulary (docs/01 §3.2).
//
// The enum member names are C# conventions; the canonical wire/storage names
// are the UPPER_SNAKE strings owned by TripStateRules. Persistence stores the
// canonical names as text and must roundtrip them exactly.
public enum TripState
{
    Matching = 0,
    DriverReserved = 1,
    DriverAccepted = 2,
    ReadyToStart = 3,
    Recovering = 4,
    InProgress = 5,
    Completed = 6,
    Cancelled = 7,
    MatchFailed = 8,
    // Added after the original numeric members so persisted/existing values
    // and wire names remain stable; storage is canonical text.
    DriverArrived = 9,
}

// Structural Trip-state policy owned by Slice 1 (docs/01 §3.2, RHI-004).
//
// This guard knows ONLY terminal monotonicity: a terminal Trip never returns
// to an active state. Per-transition business legality (who may move MATCHING
// to DRIVER_RESERVED, when cancel is legal, ...) belongs to W5 intent methods,
// which will call Trip.TransitionTo after their own precondition checks.
public static class TripStateRules
{
    public static bool IsTerminal(TripState state) =>
        state is TripState.Completed or TripState.Cancelled or TripState.MatchFailed;

    // Trip-scoped chat is available only once a Driver is assigned and until
    // the Trip reaches a terminal state. MATCHING/RECOVERING have no current
    // counterpart to talk to; the terminal states keep their history but
    // reject new traffic with CHAT_CLOSED.
    public static bool IsChatOpen(TripState state) =>
        state is TripState.DriverReserved or TripState.DriverAccepted or
            TripState.DriverArrived or TripState.ReadyToStart or TripState.InProgress;

    public static string ToCanonicalName(TripState state) => state switch
    {
        TripState.Matching => "MATCHING",
        TripState.DriverReserved => "DRIVER_RESERVED",
        TripState.DriverAccepted => "DRIVER_ACCEPTED",
        TripState.ReadyToStart => "READY_TO_START",
        TripState.Recovering => "RECOVERING",
        TripState.InProgress => "IN_PROGRESS",
        TripState.Completed => "COMPLETED",
        TripState.Cancelled => "CANCELLED",
        TripState.MatchFailed => "MATCH_FAILED",
        TripState.DriverArrived => "DRIVER_ARRIVED",
        _ => throw new ArgumentOutOfRangeException(nameof(state), state, "Unknown TripState."),
    };

    // Unknown persisted values fail closed: never silently map to a default.
    public static TripState ParseCanonicalName(string name) => name switch
    {
        "MATCHING" => TripState.Matching,
        "DRIVER_RESERVED" => TripState.DriverReserved,
        "DRIVER_ACCEPTED" => TripState.DriverAccepted,
        "READY_TO_START" => TripState.ReadyToStart,
        "RECOVERING" => TripState.Recovering,
        "IN_PROGRESS" => TripState.InProgress,
        "COMPLETED" => TripState.Completed,
        "CANCELLED" => TripState.Cancelled,
        "MATCH_FAILED" => TripState.MatchFailed,
        "DRIVER_ARRIVED" => TripState.DriverArrived,
        _ => throw new InvalidOperationException($"Unknown persisted Trip state '{name}'."),
    };
}
