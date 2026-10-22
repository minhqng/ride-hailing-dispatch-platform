using System.Data;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

namespace Driver.Application;

/// <summary>
/// PostgreSQL-authoritative OFFLINE → AVAILABLE operation. The Driver row is
/// locked and transitioned before the derived Redis projection is contacted;
/// Redis never supplies the lifecycle version or an authority fallback.
/// </summary>
public sealed class GoOnlineService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;
    private readonly TimeProvider _clock;
    private readonly DriverProjectionUpdater _projectionUpdater;

    public GoOnlineService(
        DbContextOptions<DriverDbContext> dbOptions,
        TimeProvider clock,
        DriverProjectionUpdater projectionUpdater)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _projectionUpdater = projectionUpdater ?? throw new ArgumentNullException(nameof(projectionUpdater));
    }

    public static readonly TimeSpan GoOnlineFixMaxAge = TimeSpan.FromMinutes(2);
    public static readonly TimeSpan FutureSkewTolerance = TimeSpan.FromSeconds(60);

    public async Task<GoOnlineOutcome> GoOnlineAsync(GoOnlineRequest request, CancellationToken ct = default)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (string.IsNullOrWhiteSpace(request.DriverId))
            return new GoOnlineOutcome.ValidationFailure("driverId must be non-blank.");
        if (!LocationValidator.IsValid(request.Location))
            return new GoOnlineOutcome.ValidationFailure("The location sample is invalid.");
        if (request.SessionEpoch < 0)
            return new GoOnlineOutcome.ValidationFailure("sessionEpoch must be non-negative.");

        var now = _clock.GetUtcNow().UtcDateTime;
        var capturedAt = request.Location.CapturedAt.ToUniversalTime();
        if (capturedAt > now + FutureSkewTolerance)
            return new GoOnlineOutcome.ValidationFailure("The location timestamp is too far in the future.");
        if (now - capturedAt > GoOnlineFixMaxAge)
            return new GoOnlineOutcome.StaleFix();

        ct.ThrowIfCancellationRequested();
        var commitStarted = false;
        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);

            var row = await LockLifecycleRowAsync(db, request.DriverId, ct).ConfigureAwait(false);
            if (row is null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new GoOnlineOutcome.NotFound();
            }

            if (!MatchesSessionEpoch(row, request.Location.DeviceSessionId, request.SessionEpoch))
                return new GoOnlineOutcome.StaleCommand("lifecycle-session-retired");

            if (row.Status == DriverStatus.Available)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                if (IsExactOnlineReplay(row, request.Location))
                    return new GoOnlineOutcome.ReplayAlreadyOnline(request.DriverId, row.Version);
                if (IsStaleAgainstLifecycleFence(row, request.Location))
                    return new GoOnlineOutcome.StaleCommand("lifecycle-command-stale");
                return new GoOnlineOutcome.StateConflict("AVAILABLE", row.Version);
            }

            if (row.Status != DriverStatus.Offline)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new GoOnlineOutcome.StateConflict(ToStatusToken(row.Status), row.Version);
            }

            if (!IsNewOnlineCommand(row, request.Location, out var fenceReason))
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new GoOnlineOutcome.StaleCommand(fenceReason);
            }

            var aggregate = new DriverAggregate(row.DriverId, DriverStatus.Offline, row.Version);
            if (!aggregate.TryGoOnline(locationValidAndFresh: true))
                throw new InvalidOperationException(
                    $"GoOnline guard rejected freshly validated driver '{request.DriverId}'; refusing to decide.");

            await PersistOnlineAsync(
                db, request.DriverId, row.Version, aggregate.Version, request.Location, now, ct)
                .ConfigureAwait(false);
            await DriverOutboxWriter.WriteAsync(db, request.DriverId, aggregate.Version,
                Driver.Messaging.DriverTransitionEvents.Available, now,
                new(CausationId: request.Location.MessageId), ct: ct);
            commitStarted = true;
            await tx.CommitAsync(ct).ConfigureAwait(false);

            var projection = await ProjectCommittedOnlineAsync(
                request.DriverId, aggregate.Version, request.Location, request.SessionEpoch, ct).ConfigureAwait(false);
            return new GoOnlineOutcome.WentOnline(request.DriverId, aggregate.Version, projection);
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            // A connection loss while COMMIT is in flight is not evidence that
            // the transition rolled back. The caller must read Driver state.
            return commitStarted
                ? new GoOnlineOutcome.CommitOutcomeUnknown("unknown:driver-db-commit")
                : new GoOnlineOutcome.DependencyUnavailable("degraded:driver-db-unavailable");
        }
    }

    private static bool IsExactOnlineReplay(LifecycleDriverRow row, LocationSample incoming) =>
        string.Equals(row.LifecycleCommand, "GO_ONLINE", StringComparison.Ordinal) &&
        string.Equals(row.LifecycleSessionId, incoming.DeviceSessionId, StringComparison.Ordinal) &&
        row.LifecycleSequenceNo == incoming.SequenceNo &&
        string.Equals(row.LifecycleMessageId, incoming.MessageId, StringComparison.Ordinal);

    private static bool IsStaleAgainstLifecycleFence(LifecycleDriverRow row, LocationSample incoming)
    {
        if (HasAbsentLifecycleFence(row))
            return false;
        if (!HasCompleteLifecycleFence(row))
            return true;
        if (string.Equals(row.LifecycleSessionId, incoming.DeviceSessionId, StringComparison.Ordinal))
            return incoming.SequenceNo <= row.LifecycleSequenceNo!.Value;
        // A client timestamp is telemetry, not a server-issued session-rebind
        // credential. A populated fence belongs to its established session.
        return true;
    }

    private static bool IsNewOnlineCommand(
        LifecycleDriverRow row,
        LocationSample incoming,
        out string reason)
    {
        reason = string.Empty;
        if (HasAbsentLifecycleFence(row))
            return true;

        if (!HasCompleteLifecycleFence(row))
        {
            reason = "lifecycle-fence-corrupt";
            return false;
        }

        if (string.Equals(row.LifecycleSessionId, incoming.DeviceSessionId, StringComparison.Ordinal))
        {
            if (incoming.SequenceNo > Math.Max(row.LifecycleSequenceNo!.Value, row.LocationSequenceNo ?? -1))
                return true;
            reason = "same-session-sequence-not-new";
            return false;
        }

        // Session rebinding needs an explicitly trusted protocol. None exists
        // on this endpoint, so a delayed prior session can never resurrect an
        // OFFLINE driver merely by supplying a newer client timestamp.
        reason = "lifecycle-session-mismatch";
        return false;
    }

    internal static bool HasAbsentLifecycleFence(LifecycleDriverRow row) =>
        row.LifecycleSessionId is null && row.LifecycleSequenceNo is null &&
        row.LifecycleMessageId is null && row.LifecycleCapturedAt is null &&
        row.LifecycleCommand is null;

    internal static bool MatchesSessionEpoch(LifecycleDriverRow row, string session, long epoch) =>
        epoch == row.SessionEpoch && (epoch == 0 || string.Equals(session, row.LifecycleSessionId, StringComparison.Ordinal));

    internal static bool HasCompleteLifecycleFence(LifecycleDriverRow row) =>
        !string.IsNullOrWhiteSpace(row.LifecycleSessionId) && row.LifecycleSequenceNo is not null &&
        !string.IsNullOrWhiteSpace(row.LifecycleMessageId) && row.LifecycleCapturedAt is not null &&
        !string.IsNullOrWhiteSpace(row.LifecycleCommand);

    private static async Task PersistOnlineAsync(
        DriverDbContext db,
        string driverId,
        int lockedVersion,
        int resultingVersion,
        LocationSample location,
        DateTime nowUtc,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE drivers SET status = $1, version = $2, updated_at = $3, " +
            "lifecycle_session_id = $4, lifecycle_sequence_no = $5, lifecycle_message_id = $6, " +
            "lifecycle_captured_at = $7, lifecycle_command = 'GO_ONLINE' " +
            "WHERE driver_id = $8 AND status = 'OFFLINE' AND version = $9";
        AddParam(cmd, "AVAILABLE");
        AddParam(cmd, resultingVersion);
        AddParam(cmd, nowUtc);
        AddParam(cmd, location.DeviceSessionId);
        AddParam(cmd, location.SequenceNo);
        AddParam(cmd, location.MessageId);
        AddParam(cmd, location.CapturedAt.ToUniversalTime());
        AddParam(cmd, driverId);
        AddParam(cmd, lockedVersion);

        var affected = await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
        if (affected != 1)
            throw new InvalidOperationException(
                $"Driver online write affected {affected} rows for '{driverId}'; refusing to commit a partial mutation.");
    }

    private async Task<ReservationProjectionOutcome> ProjectCommittedOnlineAsync(
        string driverId,
        int version,
        LocationSample location,
        long sessionEpoch,
        CancellationToken ct)
    {
        try
        {
            var outcome = await _projectionUpdater
                .UpdateAsync(driverId, DriverStatus.Available, version, location, ct, sessionEpoch)
                .ConfigureAwait(false);
            return outcome.Result == ProjectionResult.Applied
                ? new ReservationProjectionOutcome(ReservationProjectionResult.Applied, outcome.Reason)
                : new ReservationProjectionOutcome(ReservationProjectionResult.Degraded, outcome.Reason);
        }
        catch (StackExchange.Redis.RedisTimeoutException)
        {
            // This client timeout derives from TimeoutException, not RedisException.
            // The authoritative commit already completed; only projection is uncertain.
            return new ReservationProjectionOutcome(ReservationProjectionResult.Degraded, "degraded:redis-timeout");
        }
    }

    internal sealed record LifecycleDriverRow(
        string DriverId,
        DriverStatus Status,
        int Version,
        Guid? ReservationId,
        Guid? ReservedTripId,
        string? LifecycleSessionId,
        long? LifecycleSequenceNo,
        string? LifecycleMessageId,
        DateTime? LifecycleCapturedAt,
        string? LifecycleCommand,
        long SessionEpoch = 0,
        long? LocationSequenceNo = null);

    internal static async Task<LifecycleDriverRow?> LockLifecycleRowAsync(
        DriverDbContext db,
        string driverId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "SELECT driver_id, status, version, reservation_id, reserved_trip_id, lifecycle_session_id, " +
            "lifecycle_sequence_no, lifecycle_message_id, lifecycle_captured_at, lifecycle_command, session_epoch, location_sequence_no " +
            "FROM drivers WHERE driver_id = $1 FOR UPDATE";
        AddParam(cmd, driverId);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;

        var status = ParseStatus(reader.GetString(1));
        Guid? reservationId = await reader.IsDBNullAsync(3, ct).ConfigureAwait(false) ? null : reader.GetGuid(3);
        Guid? tripId = await reader.IsDBNullAsync(4, ct).ConfigureAwait(false) ? null : reader.GetGuid(4);
        if (status == DriverStatus.Reserved && (reservationId is null || tripId is null))
            throw new InvalidOperationException($"Persisted driver '{reader.GetString(0)}' is RESERVED without reservation identity; refusing to decide.");

        return new LifecycleDriverRow(
            reader.GetString(0), status, reader.GetInt32(2), reservationId, tripId,
            await reader.IsDBNullAsync(5, ct).ConfigureAwait(false) ? null : reader.GetString(5),
            await reader.IsDBNullAsync(6, ct).ConfigureAwait(false) ? null : reader.GetInt64(6),
            await reader.IsDBNullAsync(7, ct).ConfigureAwait(false) ? null : reader.GetString(7),
            await reader.IsDBNullAsync(8, ct).ConfigureAwait(false) ? null : reader.GetDateTime(8),
            await reader.IsDBNullAsync(9, ct).ConfigureAwait(false) ? null : reader.GetString(9),
            reader.GetInt64(10),
            await reader.IsDBNullAsync(11, ct).ConfigureAwait(false) ? null : reader.GetInt64(11));
    }

    internal static DriverStatus ParseStatus(string status) => status switch
    {
        DriverRowStatuses.Offline => DriverStatus.Offline,
        DriverRowStatuses.Available => DriverStatus.Available,
        DriverRowStatuses.Reserved => DriverStatus.Reserved,
        DriverRowStatuses.OnTrip => DriverStatus.OnTrip,
        _ => throw new InvalidOperationException($"Persisted driver status '{status}' is unknown; refusing to decide."),
    };

    internal static string ToStatusToken(DriverStatus status) => status switch
    {
        DriverStatus.Offline => "OFFLINE",
        DriverStatus.Available => "AVAILABLE",
        DriverStatus.Reserved => "RESERVED",
        DriverStatus.OnTrip => "ON_TRIP",
        _ => "UNKNOWN",
    };

    internal static void AddParam(System.Data.Common.DbCommand cmd, object? value)
    {
        var parameter = cmd.CreateParameter();
        parameter.Value = value ?? DBNull.Value;
        cmd.Parameters.Add(parameter);
    }
}
