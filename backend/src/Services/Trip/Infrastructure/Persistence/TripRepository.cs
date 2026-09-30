using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

// Minimal Trip-specific persistence adapter for Slice 1: add, reload as a
// detached domain aggregate, and save one authoritative mutation with guarded
// optimistic concurrency. No generic repository, no unit of work, no interface
// ceremony: one concrete class is sufficient until Slice 2 proves more.
//
// Concurrency design: SaveAsync reloads the row TRACKED in the calling
// context and maps the domain's N+1 values onto it. EF therefore keeps
// OriginalValue = N (loaded from the database) while CurrentValue = N+1, so
// the UPDATE carries WHERE version = N. Detached attach (which would set
// OriginalValue = CurrentValue and destroy stale-write protection) is never
// used. A fast pre-check turns obviously stale or double saves into the same
// narrow conflict; the database WHERE remains the authoritative guard.
public sealed class TripRepository(TripDbContext db)
{
    public async Task AddAsync(Domain.Trip trip, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(trip);

        db.Trips.Add(TripMapper.ToRecord(trip));
        await db.SaveChangesAsync(cancellationToken).ConfigureAwait(false);
        trip.MarkPersisted();
    }

    // Returns a detached domain aggregate: tracking is cleared by projection
    // (AsNoTracking), so later mutation + SaveAsync is the only write path and
    // mapping alone can never bump Version.
    public async Task<Domain.Trip?> GetAsync(Guid tripId, CancellationToken cancellationToken = default)
    {
        var record = await db.Trips
            .AsNoTracking()
            .SingleOrDefaultAsync(r => r.TripId == tripId, cancellationToken)
            .ConfigureAwait(false);

        return record is null ? null : TripMapper.ToDomain(record);
    }

    // Persists the aggregate's current state with guarded optimistic
    // concurrency. The writer declares its base via PersistedVersion (the
    // revision this instance was loaded/created at): the database row must
    // still be at that base, otherwise the writer is stale and loses with a
    // narrow conflict. Comparing against the declared base — not against
    // Version - 1 — is what distinguishes "no mutation yet" (base == Version
    // == database: harmless no-op) from "stale writer" (same in-memory
    // Version, older base than the database: conflict).
    public async Task SaveAsync(Domain.Trip trip, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(trip);

        var tracked = await db.Trips
            .SingleOrDefaultAsync(r => r.TripId == trip.TripId, cancellationToken)
            .ConfigureAwait(false);

        if (tracked is null)
        {
            throw new TripNotFoundException(trip.TripId);
        }

        if (tracked.Version != trip.PersistedVersion)
        {
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version);
        }

        TripMapper.ApplyToRecord(trip, tracked);

        // Pin the concurrency guard to the declared base (equal to the just
        // loaded database value here) while CurrentValue carries the new
        // revision, so the UPDATE is WHERE version = base. Never attach a
        // detached record: that would set OriginalValue = CurrentValue and
        // silently disable stale-write protection.
        db.Entry(tracked).Property(r => r.Version).OriginalValue = trip.PersistedVersion;

        try
        {
            await db.SaveChangesAsync(cancellationToken).ConfigureAwait(false);
        }
        catch (DbUpdateConcurrencyException ex)
        {
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version, ex);
        }

        trip.MarkPersisted();
    }
}
