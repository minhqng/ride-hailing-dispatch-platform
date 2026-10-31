using RideHailing.Observability;
using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

namespace Driver.Application;

/// <summary>
/// W7 Driver-owned guarded ReleaseDriver application primitive (B-W07-02,
/// B-W07-03; docs/01 §6.7, §6.9; docs/02 §12.4).
///
/// Algorithm:
/// <code>
/// BEGIN READ COMMITTED
/// SELECT ... FROM drivers WHERE driver_id = @id FOR UPDATE  -- one row locked
/// evaluate the FRESH locked row plus the targeted history identity
/// if current RESERVED(R,T) matches exactly and history R is active:
///   hydrate aggregate at v, TryReleaseExact(R,T) once → AVAILABLE, v+1
///   UPDATE driver (fenced by driverId+status+R+T+version, exactly 1 row)
///   UPDATE history SET released_at/reason WHERE R AND released_at IS NULL (exactly 1 row)
/// COMMIT (both or neither)
/// post-commit projection refresh outside the transaction (never authority)
/// </code>
///
/// Release-target policy (task §18; docs/01 §3.1 "according to policy"):
/// success always lands AVAILABLE. OFFLINE is reachable only via explicit
/// <c>GoOffline</c>. Rationale: the Driver DB owns no authoritative location
/// validity to gate AVAILABLE, and candidate eligibility additionally
/// requires fresh location — so a released AVAILABLE row without a fresh
/// sample is merely ineligible, never unsafe. No location/session data is
/// fabricated to justify any other target.
///
/// Replay/exactly-once (§19): the first success increments once and marks
/// history once; a retry of the same (D,T,R) observes durable history and
/// returns <c>ReplayAlreadyReleased</c> with no second write.
///
/// ABA safety (§20): the mutation predicate fences on the CURRENT
/// (reservationId, reservedTripId). A late Release(R1) against current R2
/// matches zero rows as a mutation and classifies as
/// <c>StaleReservationConflict</c> — R2 untouched, R1 never resurrected.
///
/// Rules mirror Reserve: one row locked first, then targeted history work;
/// no Redis/HTTP/Matching I/O inside the transaction; per-call DbContext;
/// version increments exactly once per successful transition and never on
/// replay/conflict/validation/lookup.
/// </summary>
public sealed class ReleaseDriverService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;
    private readonly TimeProvider _clock;
    private readonly IDriverReservationProjection _projection;
    private readonly ILogger<ReleaseDriverService>? _logger;

    public ReleaseDriverService(
        DbContextOptions<DriverDbContext> dbOptions,
        TimeProvider clock,
        IDriverReservationProjection projection,
        ILogger<ReleaseDriverService>? logger = null)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _projection = projection ?? throw new ArgumentNullException(nameof(projection));
        _logger = logger;
    }

    public async Task<ReleaseDriverOutcome> ReleaseAsync(
        ReleaseDriverRequest request,
        CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => DriverTelemetry.Source.StartActivity("driver.release"));
        if (request is not null)
        {
            activity?.SetTag("driverId", request.DriverId);
            activity?.SetTag("tripId", request.TripId);
            activity?.SetTag("reservationId", request.ReservationId);
        }
        try
        {
            var outcome = await ReleaseCoreAsync(request!, ct).ConfigureAwait(false);
            SafeTelemetry.Try(() => DriverTelemetry.RecordRelease(activity, outcome));
            SafeTelemetry.Try(() => _logger?.LogInformation(
                "driver.release {ReleaseResult} driverId={DriverId} tripId={TripId} reservationId={ReservationId}",
                DriverTelemetry.ObserveRelease(outcome), request?.DriverId, request?.TripId, request?.ReservationId));
            return outcome;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            activity?.SetTag("releaseResult", "fault");
            SafeTelemetry.Try(() => DriverTelemetry.ReleaseUnknown.Add(1, new KeyValuePair<string, object?>("reason", "fault")));
            SafeTelemetry.Try(() => _logger?.LogError(
                "driver.release fault driverId={DriverId} tripId={TripId} reservationId={ReservationId}",
                request?.DriverId, request?.TripId, request?.ReservationId));
            throw;
        }
    }

    private async Task<ReleaseDriverOutcome> ReleaseCoreAsync(
        ReleaseDriverRequest request,
        CancellationToken ct)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (request.RuntimeCommand is { } wire && (!AcceptDriverTripService.Valid(wire) ||
            wire.DriverId != request.DriverId || wire.TripId != request.TripId || wire.ReservationId != request.ReservationId))
            return new ReleaseDriverOutcome.ValidationFailure("invalid-runtime-command");
        if (string.IsNullOrWhiteSpace(request.DriverId))
            return new ReleaseDriverOutcome.ValidationFailure("driverId must be non-blank.");
        if (request.TripId == Guid.Empty)
            return new ReleaseDriverOutcome.ValidationFailure("tripId must be non-empty.");
        if (request.ReservationId == Guid.Empty)
            return new ReleaseDriverOutcome.ValidationFailure("reservationId must be non-empty.");
        if (request.ReleaseReason is not null &&
            !Infrastructure.Persistence.DriverHistoryReasons.IsAllowed(request.ReleaseReason))
            return new ReleaseDriverOutcome.ValidationFailure(
                "releaseReason must be one of: released, rejected, expired, cancelled, rescue.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);
            {
                if (request.RuntimeCommand is { } runtime)
                    await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({runtime.OperationId.ToString()}, 0))", ct);
                var row = await ReserveDriverService.LockRowAsync(db, request.DriverId, ct)
                    .ConfigureAwait(false);

                // 1. Driver row missing → NotFound.
                if (row is null)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReleaseDriverOutcome.NotFound();
                }

                if (request.RuntimeCommand is { } replayCommand)
                {
                    var prior = await db.RuntimeOperations.FindAsync(["Release", replayCommand.OperationId], ct);
                    if (prior is not null)
                        return prior.Kind == "Release" && prior.CommandJson == System.Text.Json.JsonSerializer.Serialize(replayCommand)
                            ? new ReleaseDriverOutcome.ReplayAlreadyReleased(request.DriverId, request.TripId,
                                request.ReservationId, prior.Version, new(ReservationProjectionResult.Degraded, "receipt-replay"))
                            : new ReleaseDriverOutcome.ValidationFailure("operation-identity-reused");
                }

                // 2. Current RESERVED under exactly (R,T) → the only path
                // that may mutate. History R must be present and active;
                // anything else is contradictory durable truth — loud, never
                // auto-healed, never committed.
                if (row.Status == DriverStatus.Reserved &&
                    row.ReservationId == request.ReservationId &&
                    row.ReservedTripId == request.TripId)
                {
                    var active = await ReserveDriverService.LookupHistoryAsync(
                        db, request.ReservationId, ct).ConfigureAwait(false);
                    if (request.RuntimeCommand is { } guarded)
                    {
                        var lineageHistory = await db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.ReservationId == request.ReservationId, ct);
                        // Pre-start compensation wins a concurrent acceptance of the
                        // SAME reservation. Only that durable, known revision may
                        // intervene; ownership and current-row CAS remain exact.
                        var acceptance = row.Version == guarded.ExpectedVersion ? null : await db.RuntimeOperations.AsNoTracking()
                            .SingleOrDefaultAsync(x => x.Kind == "Accept" && x.DriverId == request.DriverId && x.ReservationId == request.ReservationId, ct);
                        var acceptanceOnly = lineageHistory?.VersionAtReserve == guarded.ExpectedVersion &&
                            acceptance?.Version == row.Version && row.Version == guarded.ExpectedVersion + 1;
                        if (row.Version != guarded.ExpectedVersion && !acceptanceOnly || lineageHistory?.MatchingRound != guarded.MatchingRound)
                            return new ReleaseDriverOutcome.StaleReservationConflict("version-or-round-mismatch");
                    }
                    if (active is null ||
                        !string.Equals(active.DriverId, request.DriverId, StringComparison.Ordinal) ||
                        active.TripId != request.TripId ||
                        active.ReleasedAt is not null || active.StartedAt is not null || active.CompletedAt is not null)
                    {
                        await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                        throw new InvalidOperationException(
                            $"Driver '{request.DriverId}' is RESERVED under reservation " +
                            $"'{request.ReservationId}' without matching active history; refusing to decide.");
                    }

                    var aggregate = new DriverAggregate(
                        row.DriverId, DriverStatus.Reserved, row.Version,
                        row.ReservationId, row.ReservedTripId);
                    if (!aggregate.TryReleaseExact(request.ReservationId, request.TripId))
                    {
                        await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                        throw new InvalidOperationException(
                            $"Fenced release guard rejected the freshly validated reservation " +
                            $"'{request.ReservationId}' on driver '{request.DriverId}'; refusing to decide.");
                    }

                    var now = _clock.GetUtcNow().UtcDateTime;
                    if (request.RuntimeCommand is { } committed)
                        db.RuntimeOperations.Add(new() { OperationId = committed.OperationId, Kind = "Release",
                            CommandJson = System.Text.Json.JsonSerializer.Serialize(committed), DriverId = committed.DriverId,
                            ReservationId = committed.ReservationId, Version = aggregate.Version, CommittedAt = now });
                    var reason = request.ReleaseReason ??
                        Infrastructure.Persistence.DriverHistoryReasons.Released;
                    await PersistReleaseAsync(
                        db, request, row.Version, aggregate.Version, now, ct).ConfigureAwait(false);
                    await MarkHistoryReleasedAsync(
                        db, request.ReservationId, reason, now, ct).ConfigureAwait(false);
                    var original = await db.ReservationHistory.AsNoTracking()
                        .SingleAsync(x => x.ReservationId == request.ReservationId, ct);
                    var lineage = new Driver.Messaging.DriverEventLineage(original.MatchingRound,
                        request.Lineage?.CorrelationId ?? original.CorrelationId, request.Lineage?.CausationId);
                    await DriverOutboxWriter.WriteAsync(db, request.DriverId, aggregate.Version,
                        Driver.Messaging.DriverTransitionEvents.ReservationReleased, now, lineage,
                        request.TripId, request.ReservationId, reason, ct);
                    await tx.CommitAsync(ct).ConfigureAwait(false);

                    var projection = await SafeRefreshAsync(
                        request.DriverId, DriverStatus.Available, aggregate.Version, ct)
                        .ConfigureAwait(false);
                    return new ReleaseDriverOutcome.Released(
                        request.DriverId, request.TripId, request.ReservationId,
                        aggregate.Version, projection);
                }

                // 3. Current RESERVED under a different binding → stale. The
                // requested R never owns this driver now; R2 is untouched.
                if (row.Status == DriverStatus.Reserved)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    if (row.ReservationId == request.ReservationId)
                        return new ReleaseDriverOutcome.StaleReservationConflict("trip-mismatch");
                    return new ReleaseDriverOutcome.StaleReservationConflict("stale-reservation");
                }

                // 4. Not currently reserved. ON_TRIP exits through the trip
                // lifecycle, never through release.
                if (row.Status == DriverStatus.OnTrip)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReleaseDriverOutcome.NotApplicable("on-trip");
                }

                // 5. AVAILABLE/OFFLINE: only durable history can turn this
                // into a replay. Exact (D,T,R) released → ReplayAlreadyReleased
                // (no mutation, no increment). Anything else → typed no-op.
                var history = await ReserveDriverService.LookupHistoryAsync(
                    db, request.ReservationId, ct).ConfigureAwait(false);
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                if (history is not null &&
                    string.Equals(history.DriverId, request.DriverId, StringComparison.Ordinal) &&
                    history.TripId == request.TripId &&
                    history.ReleasedAt is not null)
                {
                    var replayProjection = await SafeRefreshAsync(
                        request.DriverId, row.Status, row.Version, ct).ConfigureAwait(false);
                    return new ReleaseDriverOutcome.ReplayAlreadyReleased(
                        request.DriverId, request.TripId, request.ReservationId,
                        row.Version, replayProjection);
                }

                if (history is not null && history.DriverId == request.DriverId &&
                    history.TripId == request.TripId && history.CompletedAt is not null)
                    return new ReleaseDriverOutcome.NotApplicable("trip-completed");

                if (history is not null &&
                    (!string.Equals(history.DriverId, request.DriverId, StringComparison.Ordinal) ||
                     history.TripId != request.TripId))
                {
                    return new ReleaseDriverOutcome.StaleReservationConflict(
                        "contradictory-identity");
                }

                // History active for same (D,T,R) while the row is not
                // RESERVED by it, or no history at all → nothing to release.
                // The active-history shape is contradictory durable truth;
                // report it as a conflict, never as success, never mutating.
                if (history is not null)
                    return new ReleaseDriverOutcome.StaleReservationConflict(
                        "contradictory-identity");
                return new ReleaseDriverOutcome.NotApplicable("not-reserved");
            }
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            // Same explicit allowlist as Reserve. Around the commit boundary
            // the durable effect is UNKNOWN: retry the SAME (D,T,R), which
            // converges to Released / ReplayAlreadyReleased.
            return new ReleaseDriverOutcome.DependencyUnavailable(
                "degraded:driver-db-unavailable");
        }
    }

    /// <summary>
    /// Guarded release write under the held row lock. A write filtered only
    /// on driverId is prohibited: the predicate fences on driverId + status
    /// + reservationId + reservedTripId + locked version. Success
    /// cardinality must be exactly one; an unexpected zero is a loud
    /// invariant violation, never a benign conflict (the lock already
    /// proved the row matched a moment ago).
    /// </summary>
    private static async Task PersistReleaseAsync(
        DriverDbContext db,
        ReleaseDriverRequest request,
        int lockedVersion,
        int resultingVersion,
        DateTime nowUtc,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE drivers SET status = $1, reservation_id = NULL, reserved_trip_id = NULL, " +
            "version = $2, updated_at = $3 " +
            "WHERE driver_id = $4 AND status = 'RESERVED' AND reservation_id = $5 " +
            "AND reserved_trip_id = $6 AND version = $7";
        AddParam(cmd, "AVAILABLE");
        AddParam(cmd, resultingVersion);
        AddParam(cmd, nowUtc);
        AddParam(cmd, request.DriverId);
        AddParam(cmd, request.ReservationId);
        AddParam(cmd, request.TripId);
        AddParam(cmd, lockedVersion);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Driver release write affected {affected} rows for '{request.DriverId}'; refusing to commit a partial mutation.");
    }

    /// <summary>
    /// Completes the history lifecycle for R exactly once. The
    /// <c>released_at IS NULL</c> predicate makes a second completion match
    /// zero rows — but normal execution never reaches this write twice for
    /// the same R (replays return before mutating), so zero here is loud.
    /// </summary>
    private static async Task MarkHistoryReleasedAsync(
        DriverDbContext db,
        Guid reservationId,
        string reason,
        DateTime nowUtc,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE driver_reservation_history SET released_at = $1, release_reason = $2 " +
            "WHERE reservation_id = $3 AND released_at IS NULL AND started_at IS NULL AND completed_at IS NULL";
        AddParam(cmd, nowUtc);
        AddParam(cmd, reason);
        AddParam(cmd, reservationId);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Reservation history release affected {affected} rows for '{reservationId}'; refusing to commit a partial mutation.");
    }

    private static void AddParam(System.Data.Common.DbCommand cmd, object value)
    {
        var p = cmd.CreateParameter();
        p.Value = value;
        cmd.Parameters.Add(p);
    }

    /// <summary>
    /// Post-commit projection refresh. Never throws for infra failures and
    /// never converts an authoritative outcome: same degraded contract as
    /// Reserve.
    /// </summary>
    private async Task<ReservationProjectionOutcome> SafeRefreshAsync(
        string driverId,
        DriverStatus status,
        int version,
        CancellationToken ct)
    {
        try
        {
            return await _projection.RefreshAsync(driverId, status, version, ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            return new ReservationProjectionOutcome(
                ReservationProjectionResult.Degraded, "degraded:cancelled");
        }
        catch (Exception)
        {
            return new ReservationProjectionOutcome(
                ReservationProjectionResult.Degraded, "degraded:projection-error");
        }
    }
}
