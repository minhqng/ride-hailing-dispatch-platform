using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

namespace Driver.Application;

/// <summary>
/// W7 Driver-owned persisted GoOffline primitive (B-W07-01; docs/01 §6.5).
/// Competes with <c>ReserveDriver</c> over AVAILABLE under the same
/// single-row lock: exactly one of them wins per version, the loser
/// observes the winner's committed row and conflicts — never a silent
/// last-writer overwrite, never a detached RESERVED driver.
/// </summary>
public sealed class GoOfflineService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;
    private readonly TimeProvider _clock;
    private readonly IDriverReservationProjection _projection;

    public GoOfflineService(
        DbContextOptions<DriverDbContext> dbOptions,
        TimeProvider clock,
        IDriverReservationProjection projection)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _projection = projection ?? throw new ArgumentNullException(nameof(projection));
    }

    public async Task<GoOfflineOutcome> GoOfflineAsync(
        GoOfflineRequest request,
        CancellationToken ct = default)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (string.IsNullOrWhiteSpace(request.DriverId))
            return new GoOfflineOutcome.ValidationFailure("driverId must be non-blank.");
        if (request.ExpectedVersion < 0)
            return new GoOfflineOutcome.ValidationFailure("expectedVersion must be non-negative.");

        return await GoOfflineCoreAsync(
            request.DriverId, request.ExpectedVersion, command: null, ct).ConfigureAwait(false);
    }

    /// <summary>
    /// HTTP-facing lifecycle operation. It intentionally has no caller-
    /// supplied aggregate version: the freshly locked PostgreSQL row is the
    /// sole expected-version source and arbitrates against ReserveDriver.
    /// </summary>
    public async Task<GoOfflineOutcome> GoOfflineCurrentAsync(
        DriverLifecycleCommand command,
        CancellationToken ct = default)
    {
        if (command is null) throw new ArgumentNullException(nameof(command));
        if (string.IsNullOrWhiteSpace(command.DriverId) ||
            string.IsNullOrWhiteSpace(command.DeviceSessionId) ||
            string.IsNullOrWhiteSpace(command.MessageId) ||
            command.SequenceNo < 0 || command.SessionEpoch < 0)
            return new GoOfflineOutcome.ValidationFailure(
                "driverId, deviceSessionId, messageId and non-negative sequenceNo are required.");

        return await GoOfflineCoreAsync(command.DriverId, expectedVersion: null, command, ct)
            .ConfigureAwait(false);
    }

    private async Task<GoOfflineOutcome> GoOfflineCoreAsync(
        string driverId,
        int? expectedVersion,
        DriverLifecycleCommand? command,
        CancellationToken ct)
    {

        ct.ThrowIfCancellationRequested();

        var commitStarted = false;
        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);
            {
                var row = await GoOnlineService.LockLifecycleRowAsync(db, driverId, ct)
                    .ConfigureAwait(false);

                // 1. Driver row missing → NotFound.
                if (row is null)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.NotFound();
                }

                if (command is null ? row.SessionEpoch > 0 :
                    !GoOnlineService.MatchesSessionEpoch(row, command.DeviceSessionId, command.SessionEpoch))
                    return new GoOfflineOutcome.StaleCommand("lifecycle-session-retired");

                // 2. Already OFFLINE → replay-safe success, no second lifecycle
                //    transition. A strictly newer same-session command still
                //    persists its ordering guard under the held row lock
                //    (W7-RR-02): a newer authenticated GoOffline must fence out
                //    delayed in-flight GoOnline commands that would otherwise
                //    resurrect the Driver from below the latest known command.
                if (row.Status == DriverStatus.Offline)
                {
                    if (command is not null && IsStaleOfflineCommand(row, command))
                    {
                        await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                        return new GoOfflineOutcome.StaleCommand("lifecycle-command-stale");
                    }

                    if (command is not null && CanAdvanceOfflineFence(row, command))
                    {
                        var fencedAt = _clock.GetUtcNow().UtcDateTime;
                        await AdvanceOfflineFenceAsync(
                            db, driverId, row, command, fencedAt, ct).ConfigureAwait(false);
                        commitStarted = true;
                        await tx.CommitAsync(ct).ConfigureAwait(false);

                        // Status and version are unchanged and reservation
                        // identity is untouched, so the existing derived
                        // projection already carries the truth; no Redis write
                        // occurs on this ordering update.
                        return new GoOfflineOutcome.AlreadyOffline(driverId, row.Version);
                    }

                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.AlreadyOffline(driverId, row.Version);
                }

                // 3. RESERVED/ON_TRIP → never detach, never release, no
                // second version increment.
                if (row.Status != DriverStatus.Available)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.NotAvailable(ToStatusToken(row.Status));
                }

                // 4. AVAILABLE but stale expected version → explicit conflict.
                if (expectedVersion is not null && row.Version != expectedVersion.Value)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.VersionConflict(row.Version);
                }

                if (command is not null && !CanApplyOfflineCommand(row, command, out var fenceReason))
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.StaleCommand(fenceReason);
                }

                // 5. Fresh legal transition: exactly one domain transition,
                // exactly one increment, persisted verbatim. No reservation
                // write (matrix row: driver-local transaction only).
                var aggregate = new DriverAggregate(
                    row.DriverId, DriverStatus.Available, row.Version);
                if (!aggregate.TryGoOffline())
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    throw new InvalidOperationException(
                        $"GoOffline guard rejected freshly validated driver '{driverId}'; refusing to decide.");
                }

                var now = _clock.GetUtcNow().UtcDateTime;
                await PersistOfflineAsync(
                    db, driverId, row.Version, aggregate.Version, command, now, ct)
                    .ConfigureAwait(false);
                await DriverOutboxWriter.WriteAsync(db, driverId, aggregate.Version,
                    Driver.Messaging.DriverTransitionEvents.Offline, now,
                    command is null ? null : new(CausationId: command.MessageId), ct: ct);
                commitStarted = true;
                await tx.CommitAsync(ct).ConfigureAwait(false);

                var projection = await SafeRefreshAsync(
                    driverId, DriverStatus.Offline, aggregate.Version, ct)
                    .ConfigureAwait(false);
                return new GoOfflineOutcome.WentOffline(
                    driverId, aggregate.Version, projection);
            }
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            return commitStarted
                ? new GoOfflineOutcome.CommitOutcomeUnknown("unknown:driver-db-commit")
                : new GoOfflineOutcome.DependencyUnavailable("degraded:driver-db-unavailable");
        }
    }

    private static async Task PersistOfflineAsync(
        DriverDbContext db,
        string driverId,
        int lockedVersion,
        int resultingVersion,
        DriverLifecycleCommand? command,
        DateTime nowUtc,
        CancellationToken ct)
    {
        // Guarded write under the held row lock: the status/version
        // predicate is defense-in-depth. Exactly one row or loud.
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText = command is null
            ? "UPDATE drivers SET status = $1, version = $2, updated_at = $3 " +
              "WHERE driver_id = $4 AND status = 'AVAILABLE' AND version = $5"
            : "UPDATE drivers SET status = $1, version = $2, updated_at = $3, " +
              "lifecycle_session_id = $4, lifecycle_sequence_no = $5, lifecycle_message_id = $6, " +
              "lifecycle_captured_at = $7, lifecycle_command = 'GO_OFFLINE' " +
              "WHERE driver_id = $8 AND status = 'AVAILABLE' AND version = $9 AND " +
              "((lifecycle_session_id = $10) OR " +
              "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND lifecycle_message_id IS NULL " +
              "AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL))";
        AddParam(cmd, "OFFLINE");
        AddParam(cmd, resultingVersion);
        AddParam(cmd, nowUtc);
        if (command is null)
        {
            AddParam(cmd, driverId);
            AddParam(cmd, lockedVersion);
        }
        else
        {
            AddParam(cmd, command.DeviceSessionId);
            AddParam(cmd, command.SequenceNo);
            AddParam(cmd, command.MessageId);
            AddParam(cmd, nowUtc);
            AddParam(cmd, driverId);
            AddParam(cmd, lockedVersion);
            AddParam(cmd, command.DeviceSessionId);
        }

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Driver offline write affected {affected} rows for '{driverId}'; refusing to commit a partial mutation.");
    }

    private static void AddParam(System.Data.Common.DbCommand cmd, object value)
    {
        var p = cmd.CreateParameter();
        p.Value = value;
        cmd.Parameters.Add(p);
    }

    private static string ToStatusToken(DriverStatus status) => status switch
    {
        DriverStatus.Offline => "OFFLINE",
        DriverStatus.Available => "AVAILABLE",
        DriverStatus.Reserved => "RESERVED",
        DriverStatus.OnTrip => "ON_TRIP",
        _ => "UNKNOWN",
    };

    private static bool IsStaleOfflineCommand(
        GoOnlineService.LifecycleDriverRow row,
        DriverLifecycleCommand command)
    {
        if (!GoOnlineService.HasCompleteLifecycleFence(row))
            return !GoOnlineService.HasAbsentLifecycleFence(row);
        if (!string.Equals(row.LifecycleSessionId, command.DeviceSessionId, StringComparison.Ordinal))
            return true;
        if (row.LifecycleSequenceNo is null)
            return true;
        return command.SequenceNo < row.LifecycleSequenceNo.Value ||
            (command.SequenceNo == row.LifecycleSequenceNo.Value &&
             !string.Equals(command.MessageId, row.LifecycleMessageId, StringComparison.Ordinal));
    }

    /// <summary>
    /// W7-RR-02: under the held PostgreSQL row lock, a strictly newer
    /// same-session GoOffline received while the row is already OFFLINE may
    /// advance the durable command fence. This is a command-ordering update,
    /// not a second lifecycle transition: the aggregate status/version and
    /// reservation identity stay untouched, only the latest-accepted command
    /// identity moves forward so a delayed lower-sequence GoOnline can never
    /// be evaluated as new.
    /// </summary>
    private static bool CanAdvanceOfflineFence(
        GoOnlineService.LifecycleDriverRow row,
        DriverLifecycleCommand command)
    {
        // Only a complete established fence carries the authoritative bound
        // session. An absent W6 fence keeps the legacy recovery rules (no new
        // bootstrap is invented for already-OFFLINE rows); a partial tuple is
        // corruption and was already rejected as stale above.
        if (!GoOnlineService.HasCompleteLifecycleFence(row))
            return false;
        if (!string.Equals(row.LifecycleSessionId, command.DeviceSessionId, StringComparison.Ordinal))
            return false;
        return row.LifecycleSequenceNo is not null &&
            command.SequenceNo > row.LifecycleSequenceNo.Value;
    }

    private static async Task AdvanceOfflineFenceAsync(
        DriverDbContext db,
        string driverId,
        GoOnlineService.LifecycleDriverRow row,
        DriverLifecycleCommand command,
        DateTime nowUtc,
        CancellationToken ct)
    {
        // Guarded write under the held row lock: the status/version and
        // previous-fence predicates are defense-in-depth against a concurrent
        // fence advance. Exactly one row or loud.
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE drivers SET lifecycle_session_id = $1, lifecycle_sequence_no = $2, " +
            "lifecycle_message_id = $3, lifecycle_captured_at = $4, lifecycle_command = 'GO_OFFLINE', " +
            "updated_at = $5 " +
            "WHERE driver_id = $6 AND status = 'OFFLINE' AND version = $7 AND " +
            "lifecycle_session_id = $8 AND lifecycle_sequence_no = $9";
        AddParam(cmd, command.DeviceSessionId);
        AddParam(cmd, command.SequenceNo);
        AddParam(cmd, command.MessageId);
        AddParam(cmd, nowUtc);
        AddParam(cmd, nowUtc);
        AddParam(cmd, driverId);
        AddParam(cmd, row.Version);
        AddParam(cmd, command.DeviceSessionId);
        AddParam(cmd, row.LifecycleSequenceNo!.Value);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Driver offline fence advance affected {affected} rows for '{driverId}'; refusing to commit a partial mutation.");
    }

    private static bool CanApplyOfflineCommand(
        GoOnlineService.LifecycleDriverRow row,
        DriverLifecycleCommand command,
        out string reason)
    {
        reason = string.Empty;
        // Only an entirely absent W6 fence is eligible for the one-way
        // AVAILABLE -> OFFLINE bootstrap. Partial tuples are corruption, not
        // legacy state, and must not be silently reinitialized.
        if (GoOnlineService.HasAbsentLifecycleFence(row))
            return true;
        if (!GoOnlineService.HasCompleteLifecycleFence(row))
        {
            reason = "lifecycle-fence-corrupt";
            return false;
        }

        // GoOffline carries no client timestamp. A cross-session command has
        // no trustworthy ordering proof and must not seize lifecycle ownership.
        if (!string.Equals(row.LifecycleSessionId, command.DeviceSessionId, StringComparison.Ordinal))
        {
            reason = "lifecycle-session-mismatch";
            return false;
        }
        if (row.LifecycleSequenceNo is null || command.SequenceNo <= Math.Max(row.LifecycleSequenceNo.Value, row.LocationSequenceNo ?? -1))
        {
            reason = "same-session-sequence-not-new";
            return false;
        }
        return true;
    }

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
