namespace Matching.Application;

/// <summary>Matching-owned port. Implementations must authenticate Driver authority;
/// neither HTTP status codes nor projection data constitute reservation evidence.</summary>
public interface IDriverReservationAuthority
{
    Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct);
    Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct);

    // The operation token may represent a dependency-owned budget. Preserve
    // caller/shutdown provenance separately without changing existing adapters.
    Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken operation,
        CancellationToken caller) => QueryAsync(identity, operation);
    Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken operation,
        CancellationToken caller) => ReserveAsync(identity, operation);
}

public abstract record ReservationQueryReply
{
    public sealed record DefinitivelyRejected(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, string Reason) : ReservationQueryReply;
    public sealed record CurrentlyOwned(string DriverId, Guid TripId, Guid ReservationId, int Version) : ReservationQueryReply;
    public sealed record HistoricallyReleased(string DriverId, Guid TripId, Guid ReservationId, DateTime ReleasedAt) : ReservationQueryReply;
    public sealed record HistoricallyCompleted(string DriverId, Guid TripId, Guid ReservationId, DateTime CompletedAt) : ReservationQueryReply;
    public sealed record CurrentlyOwnedByOther(string DriverId, string Status, Guid? CurrentReservationId, Guid? CurrentTripId) : ReservationQueryReply;
    public sealed record NotObserved(string DriverId, Guid TripId, Guid ReservationId) : ReservationQueryReply;
    public sealed record ContradictoryIdentity(string Reason) : ReservationQueryReply;
    public sealed record ValidationFailure(string Reason) : ReservationQueryReply;
    public sealed record DependencyUnavailable(string Reason) : ReservationQueryReply;
}

public abstract record ReservationReserveReply
{
    public sealed record DefinitivelyRejected(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, string Reason) : ReservationReserveReply;
    public sealed record Reserved(string DriverId, Guid TripId, Guid ReservationId, int Version) : ReservationReserveReply;
    public sealed record ReplaySuccess(string DriverId, Guid TripId, Guid ReservationId, int Version) : ReservationReserveReply;
    public sealed record DifferentReservationConflict(string Reason) : ReservationReserveReply;
    public sealed record VersionConflict(int CurrentVersion) : ReservationReserveReply;
    public sealed record NotAvailable(string Reason) : ReservationReserveReply;
    public sealed record NotFound : ReservationReserveReply;
    public sealed record ContradictoryIdentity(string Reason) : ReservationReserveReply;
    public sealed record ValidationFailure(string Reason) : ReservationReserveReply;
    public sealed record DependencyUnavailable(string Reason) : ReservationReserveReply;
}
