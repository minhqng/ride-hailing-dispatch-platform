using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

/// <summary>
/// Post-commit projection seam for the W6 reservation primitive.
///
/// W6 owns no authoritative last-known GPS/session/sequence data, and the W4
/// <c>DriverProjectionUpdater</c> requires a valid <c>LocationSample</c> —
/// so no valid status-only projection update can be issued from a
/// reservation alone. Production W6 therefore reports
/// <see cref="ReservationProjectionResult.Deferred"/> with an explicit
/// reason and never fabricates latitude/longitude, sessionId, or sequence.
/// The authoritative DB reservation stays the success; projection is a
/// bounded diagnostic, never authority.
/// </summary>
public enum ReservationProjectionResult
{
    /// <summary>
    /// No valid projection input exists in W6 (no authoritative location);
    /// the reservation is preserved and the deferred seam is reported
    /// truthfully instead of inventing metadata.
    /// </summary>
    Deferred,

    /// <summary>
    /// A future location-aware projection refresh applied (not reachable in
    /// W6 production wiring).
    /// </summary>
    Applied,

    /// <summary>
    /// A projection refresh was attempted but degraded (Redis unavailable,
    /// timeout, rejected). The authoritative reservation is unaffected.
    /// </summary>
    Degraded,
}

public sealed record ReservationProjectionOutcome(
    ReservationProjectionResult Result,
    string Reason);

/// <summary>
/// Status-only projection refresh hook invoked AFTER the Driver DB commit,
/// never while holding the row lock. Implementations must never throw for
/// Redis/infra failures — they return <c>Degraded</c> instead — so a
/// projection problem can never undo or convert an authoritative success.
/// </summary>
public interface IDriverReservationProjection
{
    Task<ReservationProjectionOutcome> RefreshAsync(
        string driverId,
        Domain.DriverStatus status,
        int version,
        CancellationToken ct = default);
}

/// <summary>
/// W6 production projection: always deferred. W6 persistence owns no
/// authoritative location/session/sequence, so there is no valid W4
/// projection command to issue. Returns without I/O.
/// </summary>
public sealed class DeferredDriverReservationProjection : IDriverReservationProjection
{
    public Task<ReservationProjectionOutcome> RefreshAsync(
        string driverId,
        Domain.DriverStatus status,
        int version,
        CancellationToken ct = default) =>
        Task.FromResult(new ReservationProjectionOutcome(
            ReservationProjectionResult.Deferred,
            "deferred:no-authoritative-location-in-w6"));
}

/// <summary>
/// Production post-commit status projection. This is deliberately separate
/// from location ingress: an authoritative status change never invents a
/// coordinate. For AVAILABLE transitions the Driver's last authoritative
/// position is re-indexed at the new revision so a released or completed
/// Driver is immediately discoverable again; capturedAt is not rewritten, so
/// Matching freshness still excludes genuinely stale positions.
/// </summary>
public sealed class RedisDriverReservationProjection : IDriverReservationProjection
{
    private readonly DriverProjectionUpdater _updater;
    private readonly DbContextOptions<DriverDbContext> _dbOptions;

    public RedisDriverReservationProjection(
        DriverProjectionUpdater updater,
        DbContextOptions<DriverDbContext> dbOptions)
    {
        _updater = updater ?? throw new ArgumentNullException(nameof(updater));
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
    }

    public async Task<ReservationProjectionOutcome> RefreshAsync(
        string driverId,
        DriverStatus status,
        int version,
        CancellationToken ct = default)
    {
        ProjectionOutcome outcome;
        if (status == DriverStatus.Available)
        {
            var location = await ReadLastLocationAsync(driverId, ct).ConfigureAwait(false);
            outcome = location is { } position
                ? await _updater.UpdateStatusWithLocationAsync(
                    driverId, status, version, position.Latitude, position.Longitude, ct).ConfigureAwait(false)
                : await _updater.UpdateStatusAsync(driverId, status, version, ct).ConfigureAwait(false);
        }
        else
        {
            outcome = await _updater.UpdateStatusAsync(driverId, status, version, ct).ConfigureAwait(false);
        }

        return outcome.Result is ProjectionResult.Applied or ProjectionResult.IgnoredAsStale
            ? new ReservationProjectionOutcome(ReservationProjectionResult.Applied, outcome.Reason)
            : new ReservationProjectionOutcome(ReservationProjectionResult.Degraded, outcome.Reason);
    }

    private async Task<(double Latitude, double Longitude)?> ReadLastLocationAsync(
        string driverId,
        CancellationToken ct)
    {
        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            var row = await db.Drivers.AsNoTracking()
                .Where(d => d.DriverId == driverId)
                .Select(d => new { d.LocationLat, d.LocationLon, d.LocationCapturedAt })
                .SingleOrDefaultAsync(ct).ConfigureAwait(false);
            if (row?.LocationLat is not { } latitude ||
                row.LocationLon is not { } longitude ||
                row.LocationCapturedAt is null)
            {
                return null;
            }

            return (latitude, longitude);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            // Projection is derived: a location-read failure degrades discovery,
            // never the authoritative status transition that already committed.
            return null;
        }
    }
}
