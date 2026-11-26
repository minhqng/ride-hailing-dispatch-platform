using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;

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
            TripTelemetry.RecordTransitionRejected("stale_version");
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version);
        }

        await Trip.Application.TripWorkflow.StageAsync(db, trip, cancellationToken);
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
            TripTelemetry.RecordTransitionRejected("concurrency_conflict");
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version, ex);
        }
        catch (DbUpdateException ex) when (ex.InnerException is PostgresException
            { SqlState: PostgresErrorCodes.UniqueViolation, ConstraintName: "PK_trip_outbox" or "PK_trip_sagas" or "IX_trip_sagas_TripId_MatchingRound" })
        {
            // Two writers of revision N+1 can race on the deterministic intent
            // before EF executes UPDATE ... WHERE version=N. The whole batch
            // rolls back; this is the same losing aggregate writer, not a 500.
            TripTelemetry.RecordTransitionRejected("intent_race");
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version, ex);
        }
        catch (InvalidOperationException ex) when (ex.InnerException is DbUpdateException
            { InnerException: PostgresException { SqlState: PostgresErrorCodes.DeadlockDetected } })
        {
            // The deterministic outbox intent adds a second lock alongside the
            // guarded Trip row. Concurrent cancel/reserve writers can deadlock;
            // PostgreSQL aborts exactly one transaction. EF surfaces 40P01 as a
            // transient InvalidOperationException wrapper. Reload committed
            // truth through the same narrow conflict path instead of leaking a
            // 500; the aborted batch left no partial intent behind.
            TripTelemetry.RecordTransitionRejected("deadlock");
            throw new TripConcurrencyConflictException(trip.TripId, trip.Version, ex);
        }

        // Saga transitions (COMPENSATED / RESCUED) are staged by TripWorkflow
        // before this SaveChanges. EF reports them as modified properties only
        // on the write that actually commits the transition, so redelivery and
        // no-op saves never double count.
        CountDurableSagaTransitions();
        trip.MarkPersisted();
    }

    private void CountDurableSagaTransitions()
    {
        foreach (var entry in db.ChangeTracker.Entries<TripSaga>())
        {
            if (entry.State != EntityState.Modified) continue;
            if (string.Equals(entry.Entity.CurrentStep, "RESCUED", StringComparison.Ordinal) &&
                entry.Property(x => x.CurrentStep).IsModified)
                TripTelemetry.RecordRescueCompleted();
            if (string.Equals(entry.Entity.Status, "COMPENSATED", StringComparison.Ordinal) &&
                entry.Property(x => x.Status).IsModified)
                TripTelemetry.RecordSagaCompensation();
        }
    }

    // Slice-2 CreateRide reads. RideCreateKey rows are Trip-owned rows in the
    // same database; these lookups decide replay vs conflict vs create.
    public async Task<RideCreateKey?> FindClaimAsync(
        string riderId, string idempotencyKey, CancellationToken cancellationToken = default)
    {
        return await db.RideCreateKeys
            .AsNoTracking()
            .SingleOrDefaultAsync(
                r => r.RiderId == riderId && r.IdempotencyKey == idempotencyKey, cancellationToken)
            .ConfigureAwait(false);
    }

    // Optional quote redemption identity for CreateRide. A quote row is
    // advisory evidence only; the caller decides expiry/mismatch policy.
    public async Task<TripQuote?> FindQuoteAsync(
        Guid quoteId, string riderId, CancellationToken cancellationToken = default)
    {
        return await db.Quotes
            .AsNoTracking()
            .SingleOrDefaultAsync(
                q => q.QuoteId == quoteId && q.RiderId == riderId, cancellationToken)
            .ConfigureAwait(false);
    }

    // The canonical active Trip for one Rider, if any. Application pre-check
    // only: under race both contenders can observe none, so the partial
    // unique index remains final authority (see TryCreateWithClaimAsync).
    public async Task<Guid?> FindActiveTripIdAsync(
        string riderId, CancellationToken cancellationToken = default)
    {
        return await db.Trips
            .AsNoTracking()
            .Where(r => r.RiderId == riderId &&
                r.State != "COMPLETED" && r.State != "CANCELLED" && r.State != "MATCH_FAILED")
            .Select(r => (Guid?)r.TripId)
            .FirstOrDefaultAsync(cancellationToken)
            .ConfigureAwait(false);
    }

    // Atomic Slice-2 create: idempotency claim + authoritative Trip commit in
    // ONE PostgreSQL transaction (default Read Committed; unique indexes
    // arbitrate, no serializable, no in-memory locks).
    //
    // Returns (claimed: true) when this call won the (rider,key) identity and
    // committed claim + Trip atomically; (claimed: false, winner) when a
    // concurrent or earlier winner already owns the key and this call wrote
    // nothing. Throws ActiveRiderConflictException when the one-active-Rider
    // partial unique index rejects the Trip insert: the transaction is rolled
    // back first, so the loser's claim vanishes together with its Trip and no
    // orphan identity remains.
    //
    // Repository owns the persistence lifecycle: it is the only production
    // caller of TripMapper.CreateAuthoritative (via ToRecord) and
    // MarkPersisted on this path, exactly as Slice 1 established.
    public async Task<(bool Claimed, RideCreateKey? Winner)> TryCreateWithClaimAsync(
        Domain.Trip trip,
        string idempotencyKey,
        string requestFingerprint,
        DateTime nowUtc,
        bool stageMatchingAdmission,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(trip);
        ArgumentException.ThrowIfNullOrWhiteSpace(idempotencyKey);
        ArgumentException.ThrowIfNullOrWhiteSpace(requestFingerprint);

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        await using var tx = await db.Database
            .BeginTransactionAsync(cancellationToken)
            .ConfigureAwait(false);
        try
        {
            // Claim-first arbitration: the unique index decides same-key
            // winners without aborting the loser's transaction (ON CONFLICT
            // DO NOTHING reports 0 rows instead of raising 23505). A blocked
            // contender waits for the winner's commit/rollback, then sees the
            // decided outcome: correct under Read Committed.
            var claimed = await db.Database.ExecuteSqlRawAsync(
                """
                INSERT INTO ride_create_keys (rider_id, idempotency_key, request_fingerprint, trip_id, created_at)
                VALUES ({0}, {1}, {2}, {3}, {4})
                ON CONFLICT (rider_id, idempotency_key) DO NOTHING
                """,
                [trip.RiderId, idempotencyKey, requestFingerprint, trip.TripId, now],
                cancellationToken).ConfigureAwait(false);

            if (claimed == 0)
            {
                var winner = await FindClaimAsync(trip.RiderId, idempotencyKey, cancellationToken)
                    .ConfigureAwait(false);
                await tx.CommitAsync(cancellationToken).ConfigureAwait(false);
                return (false, winner);
            }

            // The claim is ours: persist the authoritative aggregate and its
            // first matching admission in the SAME transaction so claim, Trip
            // and outbox commit atomically (no orphan claim, no untracked Trip,
            // no MATCHING Trip whose matching request can never be reproduced).
            db.Trips.Add(TripMapper.ToRecord(trip));
            if (stageMatchingAdmission)
                Trip.Application.TripWorkflow.StageInitialMatchingRequest(db, trip, now);
            await db.SaveChangesAsync(cancellationToken).ConfigureAwait(false);
            await tx.CommitAsync(cancellationToken).ConfigureAwait(false);

            trip.MarkPersisted();
            return (true, null);
        }
        catch (DbUpdateException ex) when (IsActiveRiderConflict(ex))
        {
            try
            {
                await tx.RollbackAsync(cancellationToken).ConfigureAwait(false);
            }
            catch
            {
                // Rollback best effort; the conflict is what matters.
            }

            db.ChangeTracker.Clear();
            throw new ActiveRiderConflictException(trip.RiderId);
        }
        catch (Exception)
        {
            // Any other failure leaves the transaction uncommitted (rolled
            // back on disposal) and the change tracker clean, so a later
            // same-key retry on this context starts from a known state.
            db.ChangeTracker.Clear();
            throw;
        }
    }

    // Provider-specific inspection stays in Infrastructure: 23505 on the
    // active-Rider index means the Rider already owns an active Trip. Any
    // other unique violation (e.g. PK) is NOT an active conflict and must
    // never be misclassified as one.
    private static bool IsActiveRiderConflict(DbUpdateException ex)
    {
        var pg = ex.InnerException as PostgresException;
        pg ??= ex.InnerException?.InnerException as PostgresException;
        return pg is not null &&
            pg.SqlState == PostgresErrorCodes.UniqueViolation &&
            string.Equals(pg.ConstraintName, "ux_trips_rider_one_active", StringComparison.Ordinal);
    }
}
