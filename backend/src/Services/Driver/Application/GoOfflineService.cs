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

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);
            {
                var row = await ReserveDriverService.LockRowAsync(db, request.DriverId, ct)
                    .ConfigureAwait(false);

                // 1. Driver row missing → NotFound.
                if (row is null)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.NotFound();
                }

                // 2. Already OFFLINE → replay-safe success, no second write.
                if (row.Status == DriverStatus.Offline)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.AlreadyOffline(request.DriverId, row.Version);
                }

                // 3. RESERVED/ON_TRIP → never detach, never release, no
                // second version increment.
                if (row.Status != DriverStatus.Available)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.NotAvailable(ToStatusToken(row.Status));
                }

                // 4. AVAILABLE but stale expected version → explicit conflict.
                if (row.Version != request.ExpectedVersion)
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new GoOfflineOutcome.VersionConflict(row.Version);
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
                        $"GoOffline guard rejected freshly validated driver '{request.DriverId}'; refusing to decide.");
                }

                var now = _clock.GetUtcNow().UtcDateTime;
                await PersistOfflineAsync(
                    db, request.DriverId, row.Version, aggregate.Version, now, ct)
                    .ConfigureAwait(false);
                await tx.CommitAsync(ct).ConfigureAwait(false);

                var projection = await SafeRefreshAsync(
                    request.DriverId, DriverStatus.Offline, aggregate.Version, ct)
                    .ConfigureAwait(false);
                return new GoOfflineOutcome.WentOffline(
                    request.DriverId, aggregate.Version, projection);
            }
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            return new GoOfflineOutcome.DependencyUnavailable(
                "degraded:driver-db-unavailable");
        }
    }

    private static async Task PersistOfflineAsync(
        DriverDbContext db,
        string driverId,
        int lockedVersion,
        int resultingVersion,
        DateTime nowUtc,
        CancellationToken ct)
    {
        // Guarded write under the held row lock: the status/version
        // predicate is defense-in-depth. Exactly one row or loud.
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "UPDATE drivers SET status = $1, version = $2, updated_at = $3 " +
            "WHERE driver_id = $4 AND status = 'AVAILABLE' AND version = $5";
        AddParam(cmd, "OFFLINE");
        AddParam(cmd, resultingVersion);
        AddParam(cmd, nowUtc);
        AddParam(cmd, driverId);
        AddParam(cmd, lockedVersion);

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
