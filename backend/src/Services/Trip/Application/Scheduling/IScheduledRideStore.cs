namespace Trip.Application.Scheduling;

public enum ScheduledRideCancelStatus
{
    Cancelled,
    NotFound,
    Conflict,
}

// Persistence port for scheduled rides. The production adapter is EF/Postgres;
// unit tests use an in-memory double. ClaimAsync owns the atomic
// FOR UPDATE SKIP LOCKED claim and increments Attempts exactly once.
public interface IScheduledRideStore
{
    Task<ScheduledRide?> FindByIdempotencyKeyAsync(
        string riderId, string idempotencyKey, CancellationToken cancellationToken);

    // Inserts the row. When idempotencyKey is present and already exists for
    // the same Rider, returns the existing row instead (no second insert).
    Task<ScheduledRide> AddAsync(
        ScheduledRide ride, string? idempotencyKey, CancellationToken cancellationToken);

    Task<IReadOnlyList<ScheduledRide>> ListActiveAsync(
        string riderId, int limit, CancellationToken cancellationToken);

    Task<ScheduledRideCancelStatus> CancelAsync(
        Guid scheduledRideId, string riderId, DateTime nowUtc, CancellationToken cancellationToken);

    Task<ScheduledRide?> ClaimDueAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken);

    Task<bool> HasActiveTripAsync(string riderId, CancellationToken cancellationToken);

    Task MarkDispatchedAsync(
        Guid scheduledRideId, Guid tripId, DateTime nowUtc, CancellationToken cancellationToken);

    Task MarkRetryAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken);

    Task MarkFailedAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken);

    // Crash recovery: a row whose third attempt was claimed but never settled
    // is terminal once its lease expires.
    Task<int> FailExhaustedAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken);
}
