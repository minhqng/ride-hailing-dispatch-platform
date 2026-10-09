namespace Driver.Application;

/// <summary>
/// W7 persisted GoOffline command (B-W07-01). The W6 pure
/// <c>DriverAggregate</c> guard is insufficient for authoritative
/// concurrency — this operation locks the Driver row, checks the FRESH
/// state plus OCC version, applies the single FSM transition once and
/// persists v+1, all in one Driver-local transaction. No Redis authority.
/// </summary>
public sealed record GoOfflineRequest(
    string DriverId,
    int ExpectedVersion);
