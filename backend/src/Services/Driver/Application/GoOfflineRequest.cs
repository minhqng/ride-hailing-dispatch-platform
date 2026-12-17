namespace Driver.Application;

/// <summary>
/// Persisted GoOffline command. Locks the Driver row, checks the fresh state plus OCC
/// version, applies the single transition once and persists v+1 in one Driver-local
/// transaction. Redis is never authority.
/// </summary>
public sealed record GoOfflineRequest(
    string DriverId,
    int ExpectedVersion);
