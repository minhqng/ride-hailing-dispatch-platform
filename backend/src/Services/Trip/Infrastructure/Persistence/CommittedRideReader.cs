using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

// Trip-specific committed-state reader for exception-path CreateRide
// reconciliation (RHI-006 Ghost Replay repair).
//
// Every read runs on a FRESH TripDbContext built from the same configured
// DbContextOptions, never on the failed request context. Under the default
// Read Committed isolation a separate connection observes only durable
// committed rows: uncommitted claim/Trip writes of a failed (or still-open)
// transaction are invisible here. Replay can therefore follow only a
// committed claim AND its committed canonical Trip.
//
// Narrow by design, mirroring TripRepository's one-concrete-class style:
//   - no new package (EF Core only);
//   - no new connection-string source (options come from the existing
//     AddDbContext registration, which also keeps per-host test overrides
//     working without a second configuration surface);
//   - no Npgsql/HTTP/application types (reads + TripMapper only);
//   - no tracking (AsNoTracking: results are detached before disposal);
//   - correct disposal per call (await using);
//   - scoped lifetime like TripRepository (options are singleton config).
public sealed class CommittedRideReader(DbContextOptions<TripDbContext> options)
{
    public async Task<RideCreateKey?> FindClaimAsync(
        string riderId, string idempotencyKey, CancellationToken cancellationToken = default)
    {
        await using var db = new TripDbContext(options);
        return await db.RideCreateKeys
            .AsNoTracking()
            .SingleOrDefaultAsync(
                r => r.RiderId == riderId && r.IdempotencyKey == idempotencyKey, cancellationToken)
            .ConfigureAwait(false);
    }

    public async Task<Domain.Trip?> GetTripAsync(Guid tripId, CancellationToken cancellationToken = default)
    {
        await using var db = new TripDbContext(options);
        var record = await db.Trips
            .AsNoTracking()
            .SingleOrDefaultAsync(r => r.TripId == tripId, cancellationToken)
            .ConfigureAwait(false);

        return record is null ? null : TripMapper.ToDomain(record);
    }
}
