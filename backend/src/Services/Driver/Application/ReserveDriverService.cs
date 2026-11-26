using RideHailing.Observability;
using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;
using Npgsql;

namespace Driver.Application;

/// <summary>
/// Driver-owned reservation authority. Every request serializes on the stable
/// reservation advisory lock before locking its Driver row. Exact immutable
/// rejection evidence prevents delayed requests from committing after rejection,
/// including when the Driver did not exist when the decision was made.
/// Positive history is never rewritten as a never-committed decision.
///
/// A fresh reservation atomically inserts positive history and transitions the
/// guarded AVAILABLE row exactly once. Replays preserve identity and version;
/// rejection writes a separate durable decision without inventing a reserve or
/// release fact or incrementing the Driver aggregate. No Redis, HTTP, broker or
/// other-service database operation occurs inside the transaction.
/// Projections run only after the authoritative transaction has ended.
/// </summary>
public sealed class ReserveDriverService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;
    private readonly TimeProvider _clock;
    private readonly IDriverReservationProjection _projection;
    private readonly ILogger<ReserveDriverService>? _logger;

    public ReserveDriverService(
        DbContextOptions<DriverDbContext> dbOptions,
        TimeProvider clock,
        IDriverReservationProjection projection,
        ILogger<ReserveDriverService>? logger = null)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _projection = projection ?? throw new ArgumentNullException(nameof(projection));
        _logger = logger;
    }

    public async Task<ReserveDriverOutcome> ReserveAsync(
        ReserveDriverRequest request,
        CancellationToken ct = default)
    {
        using var activity = SafeTelemetry.Start(() => DriverTelemetry.Source.StartActivity("driver.reserve"));
        if (request is not null)
        {
            activity?.SetTag("driverId", request.DriverId);
            activity?.SetTag("tripId", request.TripId);
            activity?.SetTag("reservationId", request.ReservationId);
            activity?.SetTag("expectedVersion", request.ExpectedVersion);
        }
        try
        {
            var outcome = await ReserveCoreAsync(request!, ct).ConfigureAwait(false);
            SafeTelemetry.Try(() =>
            {
                var observation = DriverTelemetry.Observe(outcome);
                SafeTelemetry.Try(() => DriverTelemetry.RecordReserve(observation, activity));
                SafeTelemetry.Try(() => _logger?.LogInformation(
                    "driver.reserve {ReserveResult} driverId={DriverId} tripId={TripId} reservationId={ReservationId} " +
                    "expectedVersion={ExpectedVersion} resultingVersion={ResultingVersion}",
                    observation.Result, request?.DriverId, request?.TripId, request?.ReservationId,
                    request?.ExpectedVersion, observation.ResultingVersion));
            });
            return outcome;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            var unknown = new DriverTelemetry.ReserveObservation("fault", false, false, true, "fault");
            SafeTelemetry.Try(() => DriverTelemetry.RecordReserve(unknown, activity));
            SafeTelemetry.Try(() => _logger?.LogError(
                "driver.reserve fault driverId={DriverId} tripId={TripId} reservationId={ReservationId}",
                request?.DriverId, request?.TripId, request?.ReservationId));
            throw;
        }
    }

    private async Task<ReserveDriverOutcome> ReserveCoreAsync(
        ReserveDriverRequest request,
        CancellationToken ct)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (string.IsNullOrWhiteSpace(request.DriverId))
            return new ReserveDriverOutcome.ValidationFailure("driverId must be non-blank.");
        if (request.TripId == Guid.Empty)
            return new ReserveDriverOutcome.ValidationFailure("tripId must be non-empty.");
        if (request.ReservationId == Guid.Empty)
            return new ReserveDriverOutcome.ValidationFailure("reservationId must be non-empty.");
        if (request.ExpectedVersion < 0)
            return new ReserveDriverOutcome.ValidationFailure("expectedVersion must be non-negative.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);
            {
                await ReservationDecisions.LockAsync(db, request.ReservationId, ct).ConfigureAwait(false);
                var row = await LockRowAsync(db, request.DriverId, ct).ConfigureAwait(false);
                var priorHistory = await LookupHistoryAsync(db, request.ReservationId, ct).ConfigureAwait(false);
                var decision = await ReservationDecisions.ReadAsync(db, request.ReservationId, ct).ConfigureAwait(false);
                if (decision is not null)
                {
                    if (priorHistory is not null || row?.ReservationId == request.ReservationId)
                        throw new InvalidOperationException("Reservation has contradictory positive and negative evidence.");
                    if (!string.Equals(decision.DriverId, request.DriverId, StringComparison.Ordinal))
                        return new ReserveDriverOutcome.DifferentReservationConflict("reservation-identity-unique");
                    if (decision.TripId != request.TripId)
                        return new ReserveDriverOutcome.DifferentReservationConflict("contradictory-trip-binding");
                    if (decision.ExpectedVersion != request.ExpectedVersion)
                        return new ReserveDriverOutcome.DifferentReservationConflict("contradictory-version-binding");
                    return new ReserveDriverOutcome.DefinitivelyRejected(decision.DriverId, decision.TripId,
                        decision.ReservationId, decision.ExpectedVersion, decision.Reason);
                }
                // Positive identity is global, even when the requested Driver is absent/offline.
                if (priorHistory is not null && !string.Equals(priorHistory.DriverId, request.DriverId, StringComparison.Ordinal))
                    return new ReserveDriverOutcome.DifferentReservationConflict("reservation-identity-unique");
                if (priorHistory is not null && priorHistory.TripId != request.TripId)
                    return new ReserveDriverOutcome.DifferentReservationConflict("contradictory-trip-binding");

                async Task<ReserveDriverOutcome> RejectAsync(string reason, ReserveDriverOutcome historicalOutcome)
                {
                    // Existing positive lineage is never rewritten as never-committed.
                    if (priorHistory is not null)
                        return historicalOutcome;
                    if (row?.ReservationId == request.ReservationId)
                        throw new InvalidOperationException("Current reservation lacks required positive history.");
                    var inserted = await ReservationDecisions.InsertAsync(db, request, reason, _clock.GetUtcNow().UtcDateTime, ct);
                    if (inserted != 1) throw new InvalidOperationException("Reservation rejection did not insert exactly one decision.");
                    await tx.CommitAsync(ct).ConfigureAwait(false);
                    return new ReserveDriverOutcome.DefinitivelyRejected(request.DriverId, request.TripId,
                        request.ReservationId, request.ExpectedVersion, reason);
                }

                // 1. Driver row missing → NotFound.
                if (row is null)
                {
                    return await RejectAsync("not-found", new ReserveDriverOutcome.NotFound());
                }

                // 2. Same R + same T already current → coherence probe on the
                // durable history identity, then ReplaySuccess with no write.
                // A RESERVED row without its required active history row is
                // contradictory durable truth and stays loud — never a silent
                // replay, never auto-healed by overwriting history.
                if (row.Status == DriverStatus.Reserved &&
                    row.ReservationId == request.ReservationId &&
                    row.ReservedTripId == request.TripId)
                {
                    var coherent = await LookupHistoryAsync(db, request.ReservationId, ct)
                        .ConfigureAwait(false);
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    if (coherent is null ||
                        coherent.DriverId != request.DriverId ||
                        coherent.TripId != request.TripId ||
                        coherent.ReleasedAt is not null || coherent.StartedAt is not null || coherent.CompletedAt is not null)
                    {
                        throw new InvalidOperationException(
                            $"Driver '{request.DriverId}' is RESERVED under reservation " +
                            $"'{request.ReservationId}' without matching active history; refusing to decide.");
                    }

                    var replayProjection = await SafeRefreshAsync(
                        request.DriverId, DriverStatus.Reserved, row.Version, ct).ConfigureAwait(false);
                    return new ReserveDriverOutcome.ReplaySuccess(
                        request.DriverId, request.TripId, request.ReservationId,
                        row.Version, replayProjection);
                }

                // 3. Same R but contradictory T → never replay success.
                if (row.Status == DriverStatus.Reserved &&
                    row.ReservationId == request.ReservationId)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.DifferentReservationConflict(
                        "contradictory-trip-binding");
                }

                // 4. RESERVED by a different R → never overwrite.
                if (row.Status == DriverStatus.Reserved)
                {
                    return await RejectAsync("different-reservation",
                        new ReserveDriverOutcome.DifferentReservationConflict("different-reservation"));
                }

                // 5. Any other non-AVAILABLE status → NotAvailable.
                if (row.Status != DriverStatus.Available)
                {
                    return await RejectAsync("not-available:" + ToStatusToken(row.Status),
                        new ReserveDriverOutcome.NotAvailable(ToStatusToken(row.Status)));
                }

                // 6. AVAILABLE but stale expected version → VersionConflict.
                // Same-R replay already returned above, so a retry of the
                // original attempt never lands here. The OCC gate precedes
                // the history gate: a caller with a stale view gets the
                // version truth first; neither path mutates.
                if (row.Version != request.ExpectedVersion)
                {
                    return await RejectAsync("version-conflict", new ReserveDriverOutcome.VersionConflict(row.Version));
                }

                // 6b. W7 history pre-check: R must not already be consumed
                // historically. This SELECT is advisory only — concurrent
                // requests can both observe history missing; the history PK
                // remains the ultimate arbiter (see the 23505 catch below).
                // Tokens match the post-collision classification exactly so
                // the observable outcome never depends on race timing.
                var prior = await LookupHistoryAsync(db, request.ReservationId, ct)
                    .ConfigureAwait(false);
                if (prior is not null)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    if (!string.Equals(prior.DriverId, request.DriverId, StringComparison.Ordinal))
                        return new ReserveDriverOutcome.DifferentReservationConflict(
                            "reservation-identity-unique");
                    if (prior.TripId != request.TripId)
                        return new ReserveDriverOutcome.DifferentReservationConflict(
                            "contradictory-trip-binding");
                    if (prior.ReleasedAt is not null || prior.CompletedAt is not null)
                        return new ReserveDriverOutcome.DifferentReservationConflict(
                            "already-consumed");
                    throw new InvalidOperationException(
                        $"Reservation '{request.ReservationId}' is already active for " +
                        $"driver '{request.DriverId}' while the driver row is AVAILABLE; refusing to decide.");
                }

                // 7. Fresh legal reservation: exactly one domain transition,
                // exactly one version increment, persisted verbatim, plus the
                // required history row — atomically (both commit or neither).
                var aggregate = new DriverAggregate(
                    row.DriverId, DriverStatus.Available, row.Version);
                if (!aggregate.TryReserve(request.ReservationId, request.TripId))
                {
                    return await RejectAsync("reserve-guard-rejected", new ReserveDriverOutcome.NotAvailable("reserve-guard-rejected"));
                }

                var now = _clock.GetUtcNow().UtcDateTime;
                await InsertHistoryAsync(
                    db, request, aggregate.Version, now, ct).ConfigureAwait(false);
                await PersistReservationAsync(
                    db, request, row.Version, aggregate.Version, now, ct).ConfigureAwait(false);
                await DriverOutboxWriter.WriteAsync(db, request.DriverId, aggregate.Version,
                    Driver.Messaging.DriverTransitionEvents.Reserved, now, request.Lineage,
                    request.TripId, request.ReservationId, ct: ct);
                await tx.CommitAsync(ct).ConfigureAwait(false);

                var projection = await SafeRefreshAsync(
                    request.DriverId, DriverStatus.Reserved, aggregate.Version, ct).ConfigureAwait(false);
                return new ReserveDriverOutcome.Reserved(
                    request.DriverId, request.TripId, request.ReservationId,
                    aggregate.Version, projection);
            }
        }
        catch (Exception ex) when (IsCallerCanceledQuery(ex, ct))
        {
            // Server observed query cancellation while the caller already
            // canceled: caller-cancellation semantics win. Never a
            // dependency outcome.
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsUniqueViolationOn(ex, DriverDbContext.HistoryPkName))
        {
            // W7 history-PK collision: a concurrent transaction committed R
            // first (the pre-check SELECT observed history missing, the PK
            // arbitrated). This transaction rolled back — no half reservation.
            // Classify the loser ONLY from canonical committed data; a
            // collision is never replay success merely because the token
            // matches, and never a collapsed generic conflict.
            return await ClassifyHistoryCollisionAsync(request, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (IsReservationIdentityConflict(ex))
        {
            // UNIQUE(reservation_id): this R already owns another driver row
            // (two drivers racing the same R). No second reservation, no
            // false replay, no partial mutation (transaction rolled back).
            return new ReserveDriverOutcome.DifferentReservationConflict(
                "reservation-identity-unique");
        }
        catch (Exception ex) when (IsActiveTripConflict(ex))
        {
            // Partial UNIQUE(reserved_trip_id): the trip is already actively
            // owned by another driver. Narrowly classified — never a
            // same-driver replay, never a generic uniqueness collapse.
            return new ReserveDriverOutcome.DifferentReservationConflict(
                "active-trip-owned");
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            // Explicit allowlist only (connection lifecycle, shutdown/refusal,
            // server-side timeout without caller cancel, transport failure).
            // A failure around commit observation leaves the durable effect
            // UNKNOWN: this outcome never promises zero durable write.
            return new ReserveDriverOutcome.DependencyUnavailable(
                "degraded:driver-db-unavailable");
        }
    }

    internal sealed record LockedDriverRow(
        string DriverId,
        DriverStatus Status,
        int Version,
        Guid? ReservationId,
        Guid? ReservedTripId);

    /// <summary>
    /// Targeted history identity probe (PK lookup, never a scan). Runs
    /// inside the caller's transaction while the driver row lock is held.
    /// </summary>
    internal sealed record HistoryRow(
        Guid ReservationId,
        string DriverId,
        Guid TripId,
        DateTime ReservedAt,
        DateTime? ReleasedAt,
        int VersionAtReserve, DateTime? StartedAt, DateTime? CompletedAt, int? VersionAtCompletion, int? MatchingRound);

    internal static async Task<HistoryRow?> LookupHistoryAsync(
        DriverDbContext db,
        Guid reservationId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "SELECT reservation_id, driver_id, trip_id, reserved_at, released_at, version_at_reserve, started_at, completed_at, version_at_completion, matching_round " +
            "FROM driver_reservation_history WHERE reservation_id = $1";
        var idParam = cmd.CreateParameter();
        idParam.Value = reservationId;
        cmd.Parameters.Add(idParam);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;

        var id = reader.GetGuid(0);
        var driverId = reader.GetString(1);
        var tripId = reader.GetGuid(2);
        var reservedAt = reader.GetDateTime(3);
        DateTime? releasedAt = await reader.IsDBNullAsync(4, ct).ConfigureAwait(false)
            ? null : reader.GetDateTime(4);
        var versionAtReserve = reader.GetInt32(5);
        return new HistoryRow(id, driverId, tripId, reservedAt, releasedAt, versionAtReserve,
            reader.IsDBNull(6) ? null : reader.GetDateTime(6), reader.IsDBNull(7) ? null : reader.GetDateTime(7),
            reader.IsDBNull(8) ? null : reader.GetInt32(8), reader.IsDBNull(9) ? null : reader.GetInt32(9));
    }

    /// <summary>
    /// The required history write: first ownership evidence for R, inserted
    /// in the same transaction as the driver AVAILABLE→RESERVED mutation.
    /// No dynamic SQL: every value travels as a parameter.
    /// </summary>
    private static async Task InsertHistoryAsync(
        DriverDbContext db,
        ReserveDriverRequest request,
        int versionAtReserve,
        DateTime nowUtc,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "INSERT INTO driver_reservation_history " +
            "(reservation_id, driver_id, trip_id, reserved_at, released_at, release_reason, version_at_reserve, matching_round, correlation_id, causation_id) " +
            "VALUES ($1, $2, $3, $4, NULL, NULL, $5, $6, $7, $8)";
        AddParam(cmd, request.ReservationId);
        AddParam(cmd, request.DriverId);
        AddParam(cmd, request.TripId);
        AddParam(cmd, nowUtc);
        AddParam(cmd, versionAtReserve);
        GoOnlineService.AddParam(cmd, request.Lineage?.MatchingRound);
        GoOnlineService.AddParam(cmd, request.Lineage?.CorrelationId);
        GoOnlineService.AddParam(cmd, request.Lineage?.CausationId);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Reservation history write affected {affected} rows for '{request.ReservationId}'; refusing to commit a partial mutation.");
    }

    /// <summary>
    /// Post-collision classification from canonical committed data (fresh
    /// read, outside the rolled-back transaction). Possible results:
    /// R owned elsewhere → identity conflict; contradictory T → identity
    /// conflict; already released on same D/T → already-consumed; currently
    /// owned by same D/T → same-R replay logic; anything else → loud.
    /// </summary>
    private async Task<ReserveDriverOutcome> ClassifyHistoryCollisionAsync(
        ReserveDriverRequest request,
        CancellationToken ct)
    {
        ReserveDriverOutcome result;
        await using (var db = new DriverDbContext(_dbOptions))
        {
            await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.ReadCommitted, ct);
            await ReservationDecisions.LockAsync(db, request.ReservationId, ct);
            await LockRowAsync(db, request.DriverId, ct);
            if (await ReservationDecisions.ReadAsync(db, request.ReservationId, ct) is not null)
                throw new InvalidOperationException("History collision contradicts permanent negative evidence.");
            result = await ClassifyHistoryCollisionCoreAsync(db, request, ct).ConfigureAwait(false);
            await tx.CommitAsync(ct);
        }
        if (result is ReserveDriverOutcome.ReplaySuccess replay)
        {
            var projection = await SafeRefreshAsync(request.DriverId, DriverStatus.Reserved, replay.Version, ct);
            return replay with { Projection = projection };
        }
        return result;
    }

    private async Task<ReserveDriverOutcome> ClassifyHistoryCollisionCoreAsync(
        DriverDbContext db,
        ReserveDriverRequest request,
        CancellationToken ct)
    {
        var history = await LookupHistoryAsync(db, request.ReservationId, ct).ConfigureAwait(false);
        if (history is null)
            throw new InvalidOperationException(
                $"Reservation history unique violation for '{request.ReservationId}' " +
                "but no committed history row is visible; refusing to decide.");

        if (!string.Equals(history.DriverId, request.DriverId, StringComparison.Ordinal))
            return new ReserveDriverOutcome.DifferentReservationConflict(
                "reservation-identity-unique");
        if (history.TripId != request.TripId)
            return new ReserveDriverOutcome.DifferentReservationConflict(
                "contradictory-trip-binding");
        if (history.ReleasedAt is not null || history.CompletedAt is not null)
            return new ReserveDriverOutcome.DifferentReservationConflict(
                "already-consumed");

        // Same D/T, history active: only a currently-owned row makes this a
        // replay. Anything else is contradictory durable truth — loud, never
        // fabricated success.
        var row = await LockRowNoWaitAsync(db, request.DriverId, ct).ConfigureAwait(false);
        if (row is not null &&
            row.Status == DriverStatus.Reserved &&
            row.ReservationId == request.ReservationId &&
            row.ReservedTripId == request.TripId)
        {
            return new ReserveDriverOutcome.ReplaySuccess(
                request.DriverId, request.TripId, request.ReservationId,
                row.Version, new ReservationProjectionOutcome(ReservationProjectionResult.Deferred, "awaiting-post-transaction-refresh"));
        }

        throw new InvalidOperationException(
            $"Reservation '{request.ReservationId}' is historically active for " +
            $"driver '{request.DriverId}' but the driver row is not owned by it; refusing to decide.");
    }

    /// <summary>
    /// Plain (non-locking) current-row read for post-rollback
    /// classification. No FOR UPDATE: nothing will be mutated from this
    /// observation.
    /// </summary>
    private static async Task<LockedDriverRow?> LockRowNoWaitAsync(
        DriverDbContext db,
        string driverId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "SELECT driver_id, status, version, reservation_id, reserved_trip_id " +
            "FROM drivers WHERE driver_id = $1";
        var idParam = cmd.CreateParameter();
        idParam.Value = driverId;
        cmd.Parameters.Add(idParam);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;

        var id = reader.GetString(0);
        var status = ParseStatus(reader.GetString(1));
        var version = reader.GetInt32(2);
        Guid? reservationId = await reader.IsDBNullAsync(3, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(3);
        Guid? reservedTripId = await reader.IsDBNullAsync(4, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(4);
        return new LockedDriverRow(id, status, version, reservationId, reservedTripId);
    }

    /// <summary>
    /// The production locking read. A dedicated parameterized
    /// <c>NpgsqlCommand</c> participates in the same EF transaction because
    /// EF Core may compose a LINQ operator over <c>FromSql</c> by wrapping
    /// it in a subquery — which would not be the intended PostgreSQL
    /// locking read. This command is the exact tested SQL. No dynamic SQL:
    /// the driver id travels as a parameter.
    /// </summary>
    internal static async Task<LockedDriverRow?> LockRowAsync(
        DriverDbContext db,
        string driverId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "SELECT driver_id, status, version, reservation_id, reserved_trip_id " +
            "FROM drivers WHERE driver_id = $1 FOR UPDATE";
        var idParam = cmd.CreateParameter();
        idParam.Value = driverId;
        cmd.Parameters.Add(idParam);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;

        var id = reader.GetString(0);
        var status = ParseStatus(reader.GetString(1));
        var version = reader.GetInt32(2);
        Guid? reservationId = await reader.IsDBNullAsync(3, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(3);
        Guid? reservedTripId = await reader.IsDBNullAsync(4, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(4);

        // Invalid/contradictory persisted shape stays loud: a RESERVED row
        // without identity is a defect, never a silent conflict.
        if (status == DriverStatus.Reserved && (reservationId is null || reservedTripId is null))
            throw new InvalidOperationException(
                $"Persisted driver '{id}' is RESERVED without reservation identity; refusing to decide.");

        return new LockedDriverRow(id, status, version, reservationId, reservedTripId);
    }

    private static async Task PersistReservationAsync(
        DriverDbContext db,
        ReserveDriverRequest request,
        int lockedVersion,
        int resultingVersion,
        DateTime nowUtc,
        CancellationToken ct)
    {
        // Guarded write under the held row lock: the status/version predicate
        // is defense-in-depth (the lock already excludes concurrent writers).
        // Success cardinality must be exactly one; anything else is a loud
        // invariant violation, never a silent conflict.
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE drivers SET status = $1, reservation_id = $2, reserved_trip_id = $3, " +
            "version = $4, updated_at = $5 " +
            "WHERE driver_id = $6 AND status = 'AVAILABLE' AND version = $7";
        AddParam(cmd, "RESERVED");
        AddParam(cmd, request.ReservationId);
        AddParam(cmd, request.TripId);
        AddParam(cmd, resultingVersion);
        AddParam(cmd, nowUtc);
        AddParam(cmd, request.DriverId);
        AddParam(cmd, lockedVersion);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Driver reservation write affected {affected} rows for '{request.DriverId}'; refusing to commit a partial mutation.");
    }

    private static void AddParam(System.Data.Common.DbCommand cmd, object value)
    {
        var p = cmd.CreateParameter();
        p.Value = value;
        cmd.Parameters.Add(p);
    }

    private static DriverStatus ParseStatus(string status) => status switch
    {
        "OFFLINE" => DriverStatus.Offline,
        "AVAILABLE" => DriverStatus.Available,
        "RESERVED" => DriverStatus.Reserved,
        "ON_TRIP" => DriverStatus.OnTrip,
        _ => throw new InvalidOperationException(
            $"Persisted driver status '{status}' is unknown; refusing to decide."),
    };

    private static string ToStatusToken(DriverStatus status) => status switch
    {
        DriverStatus.Offline => "OFFLINE",
        DriverStatus.Available => "AVAILABLE",
        DriverStatus.Reserved => "RESERVED",
        DriverStatus.OnTrip => "ON_TRIP",
        _ => "UNKNOWN",
    };

    /// <summary>
    /// Post-commit projection refresh. Never throws for infra failures:
    /// Redis/infra errors degrade, and even caller cancellation after a
    /// confirmed commit degrades — the authoritative success is already
    /// durable and must not be converted into a conflict or an unknown.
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

    /// <summary>
    /// Narrow history-identity arbitration: only the
    /// <c>PK_driver_reservation_history</c> unique violation maps here (the
    /// cross-generation arbiter). Any other 23505 stays loud. Never a
    /// generic dependency failure.
    /// </summary>
    internal static bool IsHistoryIdentityConflict(Exception ex) =>
        DriverDbErrors.IsUniqueViolationOn(ex, DriverDbContext.HistoryPkName);

    /// <summary>
    /// Narrow reservation-identity arbitration: only the
    /// <c>UQ_drivers_reservation_id</c> unique violation maps to an
    /// ownership conflict. Any other 23505 (active-trip index, unexpected)
    /// is handled by its own classifier or stays loud. Never a generic
    /// dependency failure (excluded from the dependency allowlist).
    /// </summary>
    internal static bool IsReservationIdentityConflict(Exception ex)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, DriverDbContext.ReservationUniqueName, StringComparison.Ordinal);
    }

    /// <summary>
    /// Narrow active-trip arbitration: only the
    /// <c>IX_drivers_active_trip</c> partial-unique violation maps here.
    /// Never treated as a same-driver replay.
    /// </summary>
    internal static bool IsActiveTripConflict(Exception ex)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, DriverDbContext.ActiveTripIndexName, StringComparison.Ordinal);
    }

    /// <summary>
    /// Explicit dependency/unavailability SQLSTATE allowlist (Matching W5
    /// taxonomy reused for the Driver boundary). Only these server-reported
    /// states map to <c>DependencyUnavailable</c>: connection-lifecycle
    /// failures (08000/08001/08003/08004/08006), transaction-resolution
    /// unknown (08007), server shutdown/refusal (57P01/57P02/57P03), and
    /// server-side query cancellation (57014) when the caller did NOT
    /// cancel. Every other server-reported class stays loud:
    /// constraint/schema/data/programming states
    /// (23505/42P01/23502/23503/23514/22001), protocol violations (08P01),
    /// and transient-marked classes such as deadlock/serialization failure
    /// (never collapsed into this business outcome). Classification is by
    /// stable <c>SqlState</c> only, never by message text.
    /// </summary>
    private static readonly HashSet<string> DependencySqlStates = new(StringComparer.Ordinal)
    {
        PostgresErrorCodes.ConnectionException, // 08000
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection, // 08001
        PostgresErrorCodes.ConnectionDoesNotExist, // 08003
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection, // 08004
        PostgresErrorCodes.ConnectionFailure, // 08006
        PostgresErrorCodes.TransactionResolutionUnknown, // 08007
        PostgresErrorCodes.AdminShutdown, // 57P01
        PostgresErrorCodes.CrashShutdown, // 57P02
        PostgresErrorCodes.CannotConnectNow, // 57P03
        PostgresErrorCodes.QueryCanceled, // 57014: only when the caller did not cancel
    };

    internal static bool IsConnectionFailure(Exception ex) => IsConnectionFailure(ex, default);

    internal static bool IsConnectionFailure(Exception ex, CancellationToken ct)
    {
        var current = ex;
        var sawNpgsql = false;
        while (current is not null)
        {
            if (current is PostgresException pg)
            {
                if (DependencySqlStates.Contains(pg.SqlState ?? string.Empty) &&
                    !(string.Equals(pg.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal) &&
                      ct.IsCancellationRequested))
                    return true;
                return false;
            }

            if (current is NpgsqlException)
                sawNpgsql = true;
            if (current is TimeoutException && current.GetType() == typeof(TimeoutException))
                sawNpgsql = true;
            current = current.InnerException;
        }

        return sawNpgsql;
    }

    internal static bool IsCallerCanceledQuery(Exception ex, CancellationToken ct) =>
        ct.IsCancellationRequested &&
        string.Equals(FindPostgresException(ex)?.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal);

    private static PostgresException? FindPostgresException(Exception ex)
    {
        var current = ex;
        while (current is not null)
        {
            if (current is PostgresException pg)
                return pg;
            current = current.InnerException;
        }

        return null;
    }
}
