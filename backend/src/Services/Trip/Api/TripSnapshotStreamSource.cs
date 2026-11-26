using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Read-only, actor-scoped snapshot projection used by the SSE endpoints.
// Returning null is the sole not-found signal: a missing Trip and a Trip
// owned by someone else are indistinguishable to the caller (404, never 403
// existence leakage), matching GET /rides/{tripId} and
// GET /driver/rides/{tripId}. Each poll reuses the Rider/Driver snapshot
// projection so the event payload stays byte-compatible with the canonical
// read endpoints (including pickup verification state, but never the PIN).
public interface ITripSnapshotStreamSource
{
    Task<TripSnapshotDto?> ReadForRiderAsync(
        Guid tripId, string riderId, CancellationToken ct);

    Task<TripSnapshotDto?> ReadForDriverAsync(
        Guid tripId, string driverId, CancellationToken ct);
}

public sealed class TripSnapshotStreamSource(TripDbContext db) : ITripSnapshotStreamSource
{
    public async Task<TripSnapshotDto?> ReadForRiderAsync(
        Guid tripId, string riderId, CancellationToken ct)
    {
        var record = await db.Trips
            .AsNoTracking()
            .SingleOrDefaultAsync(x => x.TripId == tripId, ct)
            .ConfigureAwait(false);

        if (record is null ||
            !string.Equals(record.RiderId, riderId, StringComparison.Ordinal))
            return null;

        return await CreateRideEndpoints.SnapshotAsync(db, record, ct).ConfigureAwait(false);
    }

    public async Task<TripSnapshotDto?> ReadForDriverAsync(
        Guid tripId, string driverId, CancellationToken ct)
    {
        var record = await db.Trips
            .AsNoTracking()
            .SingleOrDefaultAsync(x => x.TripId == tripId, ct)
            .ConfigureAwait(false);

        // AssignedDriverId is the authoritative current assignment. A former
        // Driver stops receiving snapshots as soon as the assignment changes.
        if (record is null ||
            !string.Equals(record.AssignedDriverId, driverId, StringComparison.Ordinal))
            return null;

        return await DriverTripEndpoints.SnapshotAsync(db, record, ct).ConfigureAwait(false);
    }
}
