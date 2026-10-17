using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

internal static class TripCleanupStore
{
    // Call only inside the transaction locking the owning Trip row.
    internal static async Task AddAsync(TripDbContext db, Guid tripId, string kind,
        string identity, string? driverId, int round, DateTime now, CancellationToken ct)
    {
        var existing = await db.CleanupIntents.FindAsync([tripId, kind, identity], ct);
        if (existing is not null)
        {
            if (existing.DriverId != driverId || existing.MatchingRound != round)
                throw new InvalidOperationException("Cleanup identity was reused with different lineage.");
            return;
        }
        db.CleanupIntents.Add(new TripCleanupIntent
        {
            TripId = tripId, Kind = kind, Identity = identity, DriverId = driverId,
            MatchingRound = round, CreatedAt = now
        });
    }
}
