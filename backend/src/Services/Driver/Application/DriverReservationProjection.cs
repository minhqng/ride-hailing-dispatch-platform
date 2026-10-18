using Driver.Domain;
using Driver.Infrastructure;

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
/// coordinate and AVAILABLE stays GEO-ineligible until a fresh authorized
/// sample is later accepted by <see cref="DriverProjectionUpdater"/>.
/// </summary>
public sealed class RedisDriverReservationProjection : IDriverReservationProjection
{
    private readonly DriverProjectionUpdater _updater;

    public RedisDriverReservationProjection(DriverProjectionUpdater updater) =>
        _updater = updater ?? throw new ArgumentNullException(nameof(updater));

    public async Task<ReservationProjectionOutcome> RefreshAsync(
        string driverId,
        DriverStatus status,
        int version,
        CancellationToken ct = default)
    {
        var outcome = await _updater.UpdateStatusAsync(driverId, status, version, ct).ConfigureAwait(false);
        return outcome.Result is ProjectionResult.Applied or ProjectionResult.IgnoredAsStale
            ? new ReservationProjectionOutcome(ReservationProjectionResult.Applied, outcome.Reason)
            : new ReservationProjectionOutcome(ReservationProjectionResult.Degraded, outcome.Reason);
    }
}
