namespace Trip.Infrastructure.Persistence;

// Narrow persistence failures. None of these carry HTTP semantics: the API layer
// maps them to API responses. Infrastructure never retries automatically.
public sealed class TripNotFoundException(Guid tripId)
    : InvalidOperationException($"Trip '{tripId}' does not exist.")
{
    public Guid TripId { get; } = tripId;
}
// A stale writer lost a guarded Version race. The winner's state is intact;
// the loser must reload and re-decide under command-specific semantics.
public sealed class TripConcurrencyConflictException(Guid tripId, long attemptedVersion, Exception? inner = null)
    : InvalidOperationException(
        $"Trip '{tripId}' was concurrently modified (stale base for Version {attemptedVersion}).",
        inner)
{
    public Guid TripId { get; } = tripId;

    public long AttemptedVersion { get; } = attemptedVersion;
}

// A persisted row cannot be rehydrated as an authoritative aggregate: either a
// legacy mechanical row without authority fields, or a corrupted value.
// Fail closed; never invent business facts.
public sealed class TripDataException(Guid tripId, string reason)
    : InvalidOperationException($"Trip '{tripId}' cannot be rehydrated: {reason}.")
{
    public Guid TripId { get; } = tripId;
}

// A CreateRide insert lost the one-active-Rider race: the partial unique
// index is final authority. The loser's transaction was rolled back
// (claim + Trip vanish together: no orphan loser identity). The caller must
// reload the canonical active Trip and report ActiveTripConflict.
public sealed class ActiveRiderConflictException(string riderId)
    : InvalidOperationException($"Rider '{riderId}' already owns an active Trip.")
{
    public string RiderId { get; } = riderId;
}
