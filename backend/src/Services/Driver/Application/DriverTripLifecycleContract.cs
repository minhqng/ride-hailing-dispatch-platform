using Driver.Messaging;

namespace Driver.Application;

public enum DriverTripOperation { Start, Complete }

/// <summary>Immutable Driver-local command. Source identifies a trusted adapter, not authentication.</summary>
public sealed record DriverTripLifecycleRequest(string DriverId, Guid TripId, Guid ReservationId,
    int MatchingRound, int ExpectedVersion, string TrustedSource, Guid OperationId,
    DriverEventLineage? Lineage = null);

public enum TripLifecyclePermission { Granted, Denied, Unknown }

/// <summary>Granted evidence must bind the entire command and operation, including original lineage.</summary>
public sealed record TripLifecycleEvidence(TripLifecyclePermission Permission,
    DriverTripOperation Operation, DriverTripLifecycleRequest Command);

/// <summary>
/// Trip owns accepted assignment, authenticated actor, payment, verified pickup and authorized start;
/// completion requires Trip's durable COMPLETED fact. A grant is not an atomic cross-service fence.
/// </summary>
public interface ITripLifecycleAuthority
{
    Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation,
        DriverTripLifecycleRequest command, CancellationToken ct);
}

public sealed class UnknownTripLifecycleAuthority : ITripLifecycleAuthority
{
    public Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation,
        DriverTripLifecycleRequest command, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult(new TripLifecycleEvidence(TripLifecyclePermission.Unknown, operation, command));
    }
}

/// <summary>An authenticated authority adapter may report transport unavailability explicitly.</summary>
public sealed class TripLifecycleAuthorityUnavailableException(string message, Exception? inner = null)
    : Exception(message, inner);

public abstract record DriverTripLifecycleOutcome
{
    public sealed record Applied(int Version, ReservationProjectionOutcome Projection) : DriverTripLifecycleOutcome;
    public sealed record Replay(int Version, ReservationProjectionOutcome Projection) : DriverTripLifecycleOutcome;
    public sealed record ValidationFailure(string Reason) : DriverTripLifecycleOutcome;
    public sealed record Conflict(string Reason) : DriverTripLifecycleOutcome;
    public sealed record AuthorityDenied : DriverTripLifecycleOutcome;
    public sealed record AuthorityUnknown : DriverTripLifecycleOutcome;
    public sealed record AuthorityUnavailable : DriverTripLifecycleOutcome;
    /// <summary>Effect may be committed. Reconcile by retrying the same immutable command.</summary>
    public sealed record DependencyUnavailable : DriverTripLifecycleOutcome;
}
