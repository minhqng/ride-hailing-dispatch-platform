using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application.Scheduling;

namespace Trip.Infrastructure.Persistence;

// EF/Postgres adapter for scheduled rides. Claiming uses SELECT ... FOR UPDATE
// SKIP LOCKED inside one short transaction; pricing and Trip creation happen
// after that transaction commits, so a slow route lookup never holds the row.
public sealed class ScheduledRideStore(TripDbContext db) : IScheduledRideStore
{
    public async Task<ScheduledRide?> FindByIdempotencyKeyAsync(
        string riderId, string idempotencyKey, CancellationToken cancellationToken)
    {
        var record = await db.ScheduledRides
            .AsNoTracking()
            .SingleOrDefaultAsync(
                r => r.RiderId == riderId && r.IdempotencyKey == idempotencyKey,
                cancellationToken)
            .ConfigureAwait(false);

        return record?.ToDomain();
    }

    public async Task<ScheduledRide> AddAsync(
        ScheduledRide ride, string? idempotencyKey, CancellationToken cancellationToken)
    {
        db.ScheduledRides.Add(ScheduledRideRecord.Create(ride, idempotencyKey));
        try
        {
            await db.SaveChangesAsync(cancellationToken).ConfigureAwait(false);
            return ride;
        }
        catch (DbUpdateException ex) when (idempotencyKey is not null && IsIdempotencyConflict(ex))
        {
            // A concurrent retry won (rider_id, idempotency_key). Return the
            // canonical row instead of surfacing a duplicate-key failure.
            db.ChangeTracker.Clear();
            var existing = await FindByIdempotencyKeyAsync(
                    ride.RiderId, idempotencyKey, cancellationToken)
                .ConfigureAwait(false);
            if (existing is null)
            {
                throw;
            }

            return existing;
        }
        catch
        {
            db.ChangeTracker.Clear();
            throw;
        }
    }

    public async Task<IReadOnlyList<ScheduledRide>> ListActiveAsync(
        string riderId, int limit, CancellationToken cancellationToken)
    {
        var records = await db.ScheduledRides
            .AsNoTracking()
            .Where(r => r.RiderId == riderId &&
                (r.Status == ScheduledRideStatus.Pending ||
                    r.Status == ScheduledRideStatus.Dispatched))
            .OrderByDescending(r => r.CreatedAt)
            .ThenByDescending(r => r.ScheduledRideId)
            .Take(Math.Max(1, limit))
            .ToListAsync(cancellationToken)
            .ConfigureAwait(false);

        return records.Select(record => record.ToDomain()).ToArray();
    }

    public async Task<ScheduledRideCancelStatus> CancelAsync(
        Guid scheduledRideId, string riderId, DateTime nowUtc, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        // Ownership and PENDING are part of the same atomic predicate: a
        // foreign Rider can never cancel another Rider's row.
        var updated = await db.ScheduledRides
            .Where(r => r.ScheduledRideId == scheduledRideId &&
                r.RiderId == riderId &&
                r.Status == ScheduledRideStatus.Pending)
            .ExecuteUpdateAsync(
                setters => setters
                    .SetProperty(r => r.Status, ScheduledRideStatus.Cancelled)
                    .SetProperty(r => r.UpdatedAt, now),
                cancellationToken)
            .ConfigureAwait(false);

        if (updated > 0)
        {
            return ScheduledRideCancelStatus.Cancelled;
        }

        var status = await db.ScheduledRides
            .AsNoTracking()
            .Where(r => r.ScheduledRideId == scheduledRideId && r.RiderId == riderId)
            .Select(r => r.Status)
            .SingleOrDefaultAsync(cancellationToken)
            .ConfigureAwait(false);

        return status switch
        {
            null => ScheduledRideCancelStatus.NotFound,
            ScheduledRideStatus.Cancelled => ScheduledRideCancelStatus.Cancelled,
            _ => ScheduledRideCancelStatus.Conflict,
        };
    }

    public async Task<ScheduledRide?> ClaimDueAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var retryBefore = now - lease;

        // The worker reuses one scope across polls. ExecuteUpdate does not
        // refresh tracked instances, so drop them before each claim to avoid
        // identity resolution returning a stale PENDING row.
        db.ChangeTracker.Clear();

        await using var transaction = await db.Database
            .BeginTransactionAsync(cancellationToken)
            .ConfigureAwait(false);

        // PostgreSQL arbitrates the claim: due PENDING rows only, attempts
        // below the limit, and a settled lease. SKIP LOCKED lets concurrent
        // workers take different rows without blocking or double-claiming.
        var record = await db.ScheduledRides
            .FromSqlRaw(
                """
                SELECT * FROM scheduled_rides
                WHERE status = 'PENDING'
                  AND scheduled_at <= {0}
                  AND attempts < {1}
                  AND updated_at <= {2}
                ORDER BY scheduled_at
                LIMIT 1
                FOR UPDATE SKIP LOCKED
                """,
                now, maxAttempts, retryBefore)
            .SingleOrDefaultAsync(cancellationToken)
            .ConfigureAwait(false);

        if (record is null)
        {
            await transaction.CommitAsync(cancellationToken).ConfigureAwait(false);
            return null;
        }

        record.RecordAttempt(now);
        await db.SaveChangesAsync(cancellationToken).ConfigureAwait(false);
        await transaction.CommitAsync(cancellationToken).ConfigureAwait(false);

        return record.ToDomain();
    }

    public Task<bool> HasActiveTripAsync(
        string riderId, CancellationToken cancellationToken) =>
        db.Trips
            .AsNoTracking()
            .AnyAsync(
                r => r.RiderId == riderId &&
                    r.State != "COMPLETED" && r.State != "CANCELLED" && r.State != "MATCH_FAILED",
                cancellationToken);

    public async Task MarkDispatchedAsync(
        Guid scheduledRideId, Guid tripId, DateTime nowUtc, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        await db.ScheduledRides
            .Where(r => r.ScheduledRideId == scheduledRideId)
            .ExecuteUpdateAsync(
                setters => setters
                    .SetProperty(r => r.Status, ScheduledRideStatus.Dispatched)
                    .SetProperty(r => r.TripId, tripId)
                    .SetProperty(r => r.LastError, (string?)null)
                    .SetProperty(r => r.UpdatedAt, now),
                cancellationToken)
            .ConfigureAwait(false);
    }

    public async Task MarkRetryAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var stored = Truncate(error);
        await db.ScheduledRides
            .Where(r => r.ScheduledRideId == scheduledRideId &&
                r.Status == ScheduledRideStatus.Pending)
            .ExecuteUpdateAsync(
                setters => setters
                    .SetProperty(r => r.LastError, stored)
                    .SetProperty(r => r.UpdatedAt, now),
                cancellationToken)
            .ConfigureAwait(false);
    }

    public async Task MarkFailedAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var stored = Truncate(error);
        await db.ScheduledRides
            .Where(r => r.ScheduledRideId == scheduledRideId &&
                r.Status == ScheduledRideStatus.Pending)
            .ExecuteUpdateAsync(
                setters => setters
                    .SetProperty(r => r.Status, ScheduledRideStatus.Failed)
                    .SetProperty(r => r.LastError, stored)
                    .SetProperty(r => r.UpdatedAt, now),
                cancellationToken)
            .ConfigureAwait(false);
    }

    public async Task<int> FailExhaustedAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        return await db.Database.ExecuteSqlRawAsync(
            """
            UPDATE scheduled_rides
            SET status = 'FAILED',
                last_error = COALESCE(last_error, 'Retry limit reached.'),
                updated_at = {0}
            WHERE status = 'PENDING'
              AND attempts >= {1}
              AND updated_at <= {2}
            """,
            [now, maxAttempts, now - lease],
            cancellationToken).ConfigureAwait(false);
    }

    private static string Truncate(string error) =>
        error.Length <= ScheduledRidePolicy.MaxErrorLength
            ? error
            : error[..ScheduledRidePolicy.MaxErrorLength];

    private static bool IsIdempotencyConflict(DbUpdateException ex)
    {
        var pg = ex.InnerException as PostgresException;
        pg ??= ex.InnerException?.InnerException as PostgresException;
        return pg is not null &&
            pg.SqlState == PostgresErrorCodes.UniqueViolation &&
            string.Equals(
                pg.ConstraintName,
                "ux_scheduled_rides_rider_idempotency",
                StringComparison.Ordinal);
    }
}
