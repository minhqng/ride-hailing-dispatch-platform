using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

public sealed record DriverSessionRecoveryRequest(Guid RequestId, long ExpectedEpoch, int ExpectedVersion);
public sealed record DriverSessionGrant(Guid RequestId, string SessionId, long Epoch);
public enum DriverSessionRecoveryStatus { Granted, NotFound, Conflict, Retired, Invalid, Unknown, Unavailable }
public sealed record DriverSessionRecoveryResult(DriverSessionRecoveryStatus Status, DriverSessionGrant? Grant = null);

public sealed class DriverSessionRecoveryService(
    DbContextOptions<DriverDbContext> options, TimeProvider clock, DriverProjectionUpdater? projection = null)
{
    public async Task<DriverSessionRecoveryResult> RecoverAsync(string driverId,
        DriverSessionRecoveryRequest request, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId) || request.RequestId == Guid.Empty ||
            request.ExpectedEpoch < 0 || request.ExpectedVersion < 0)
            return new(DriverSessionRecoveryStatus.Invalid);
        var commitStarted = false;
        try
        {
            await using var db = new DriverDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = await GoOnlineService.LockLifecycleRowAsync(db, driverId, ct);
            if (row is null) return new(DriverSessionRecoveryStatus.NotFound);
            var existing = await db.SessionRecoveries.FindAsync([driverId, request.RequestId], ct);
            if (existing is not null)
            {
                if (existing.ExpectedEpoch != request.ExpectedEpoch || existing.ExpectedVersion != request.ExpectedVersion)
                    return new(DriverSessionRecoveryStatus.Conflict);
                var replay = Resolve(existing, row.SessionEpoch, row.LifecycleSessionId);
                await tx.RollbackAsync(ct);
                if (replay.Grant is not null) await FenceProjectionAsync(driverId, replay.Grant.Epoch, ct);
                return replay;
            }
            if (row.SessionEpoch != request.ExpectedEpoch || row.Version != request.ExpectedVersion || row.SessionEpoch == long.MaxValue)
                return new(DriverSessionRecoveryStatus.Conflict);
            var epoch = checked(row.SessionEpoch + 1);
            var session = Guid.NewGuid().ToString("D");
            // Only session evidence changes: Version, status, reservation and
            // updated_at (business-state timestamp) are deliberately untouched.
            var changed = await db.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE drivers SET session_epoch = {epoch}, lifecycle_session_id = {session},
                    lifecycle_sequence_no = -1, lifecycle_message_id = {request.RequestId.ToString("D")},
                    lifecycle_captured_at = {clock.GetUtcNow().UtcDateTime}, lifecycle_command = 'SESSION_RECOVERY',
                    location_sequence_no = NULL, location_message_id = NULL, location_captured_at = NULL,
                    location_lat = NULL, location_lon = NULL, location_accuracy_meters = NULL
                WHERE driver_id = {driverId} AND session_epoch = {request.ExpectedEpoch} AND version = {request.ExpectedVersion}
                """, ct);
            if (changed != 1) throw new InvalidOperationException("Locked session recovery CAS changed an unexpected row count.");
            db.SessionRecoveries.Add(new DriverSessionRecoveryRecord
            {
                DriverId = driverId, RequestId = request.RequestId, ExpectedEpoch = request.ExpectedEpoch,
                ExpectedVersion = request.ExpectedVersion, SessionId = session, Epoch = epoch
            });
            await db.SaveChangesAsync(ct);
            commitStarted = true;
            await tx.CommitAsync(ct);
            await FenceProjectionAsync(driverId, epoch, ct);
            return new(DriverSessionRecoveryStatus.Granted, new(request.RequestId, session, epoch));
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct) || ex is IOException)
        {
            ct.ThrowIfCancellationRequested();
            return new(commitStarted ? DriverSessionRecoveryStatus.Unknown : DriverSessionRecoveryStatus.Unavailable);
        }
    }

    public async Task<DriverSessionRecoveryResult> LookupAsync(string driverId, Guid requestId, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId) || requestId == Guid.Empty) return new(DriverSessionRecoveryStatus.Invalid);
        try
        {
            await using var db = new DriverDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = await GoOnlineService.LockLifecycleRowAsync(db, driverId, ct);
            if (row is null) return new(DriverSessionRecoveryStatus.NotFound);
            var record = await db.SessionRecoveries.FindAsync([driverId, requestId], ct);
            var result = record is null ? new(DriverSessionRecoveryStatus.NotFound) : Resolve(record, row.SessionEpoch, row.LifecycleSessionId);
            await tx.RollbackAsync(ct);
            if (result.Grant is not null) await FenceProjectionAsync(driverId, result.Grant.Epoch, ct);
            return result;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            return new(DriverSessionRecoveryStatus.Unavailable);
        }
    }

    private Task FenceProjectionAsync(string driverId, long epoch, CancellationToken ct) =>
        projection is null ? Task.CompletedTask : projection.FenceSessionAsync(driverId, epoch, ct);

    private static DriverSessionRecoveryResult Resolve(DriverSessionRecoveryRecord record, long epoch, string? session) =>
        record.Epoch == epoch && record.SessionId == session
            ? new(DriverSessionRecoveryStatus.Granted, new(record.RequestId, record.SessionId, record.Epoch))
            : new(DriverSessionRecoveryStatus.Retired);
}
