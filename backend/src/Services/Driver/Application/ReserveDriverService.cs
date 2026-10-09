using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;
using Npgsql;

namespace Driver.Application;

/// <summary>
/// W6 Driver-owned ReserveDriver application primitive (B-W06-01…B-W06-03).
///
/// Algorithm (docs/01 §6.3, docs/02 §12.3):
/// <code>
/// BEGIN READ COMMITTED
/// SELECT ... FROM drivers WHERE driver_id = @id FOR UPDATE  -- one row locked
/// evaluate the FRESH locked row (never a pre-lock observation)
/// if legal: hydrate aggregate at v, TryReserve(R,T) exactly once, persist v+1
/// COMMIT
/// post-commit projection refresh outside the transaction (never authority)
/// </code>
///
/// Rules: exactly one Driver row locked; no Redis lock; no process-local
/// semaphore as authority; no Matching DB operation; no HTTP/broker/Redis
/// I/O inside the transaction; each call uses its own DbConnection (the
/// service holds no mutable state and is safe to share across concurrent
/// actors — the database row lock is the only contention control).
///
/// Version accounting (single source): locked row v → aggregate(v) →
/// TryReserve once → aggregate v+1 → persist v+1. No second SQL increment.
/// </summary>
public sealed class ReserveDriverService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;
    private readonly TimeProvider _clock;
    private readonly IDriverReservationProjection _projection;

    public ReserveDriverService(
        DbContextOptions<DriverDbContext> dbOptions,
        TimeProvider clock,
        IDriverReservationProjection projection)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _projection = projection ?? throw new ArgumentNullException(nameof(projection));
    }

    public async Task<ReserveDriverOutcome> ReserveAsync(
        ReserveDriverRequest request,
        CancellationToken ct = default)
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
                var row = await LockRowAsync(db, request.DriverId, ct).ConfigureAwait(false);

                // 1. Driver row missing → NotFound.
                if (row is null)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.NotFound();
                }

                // 2. Same R + same T already current → ReplaySuccess, no write.
                if (row.Status == DriverStatus.Reserved &&
                    row.ReservationId == request.ReservationId &&
                    row.ReservedTripId == request.TripId)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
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
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.DifferentReservationConflict(
                        "different-reservation");
                }

                // 5. Any other non-AVAILABLE status → NotAvailable.
                if (row.Status != DriverStatus.Available)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.NotAvailable(ToStatusToken(row.Status));
                }

                // 6. AVAILABLE but stale expected version → VersionConflict.
                // Same-R replay already returned above, so a retry of the
                // original attempt never lands here.
                if (row.Version != request.ExpectedVersion)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.VersionConflict(row.Version);
                }

                // 7. Fresh legal reservation: exactly one domain transition,
                // exactly one version increment, persisted verbatim.
                var aggregate = new DriverAggregate(
                    row.DriverId, DriverStatus.Available, row.Version);
                if (!aggregate.TryReserve(request.ReservationId, request.TripId))
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new ReserveDriverOutcome.NotAvailable("reserve-guard-rejected");
                }

                var now = _clock.GetUtcNow().UtcDateTime;
                await PersistReservationAsync(
                    db, request, row.Version, aggregate.Version, now, ct).ConfigureAwait(false);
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
