using System.Globalization;
using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using StackExchange.Redis;

namespace Driver.Api;

// Minimal W05 Driver online/location HTTP seam (D-W05-01/02/05/06).
//
// Scope: authenticated Driver transitions (GoOnline/GoOffline), validated
// location ingress, and canonical state readback. These endpoints operate
// strictly on the W04 derived projection (Redis) with aggregate guards and
// version/freshness discipline; they do not invent a new authority store.
// Durable Postgres-backed Driver state and reservation/OCC fencing arrive
// with B-W06/W07 and must reuse these guards, never bypass them.
//
// Security: every endpoint requires the Driver role; driverId NEVER comes
// from the request body/query and is always the authenticated subject.
// No unauthenticated write exists on this surface.
public static class DriverEndpoints
{
    /// <summary>
    /// Maximum accepted age of the GoOnline fix location. Older fixes cannot
    /// authorize OFFLINE → AVAILABLE (B-W04-02 freshness flag).
    /// </summary>
    public static readonly TimeSpan GoOnlineFixMaxAge = TimeSpan.FromMinutes(2);

    /// <summary>
    /// Maximum permitted future skew of client timestamps. Beyond this the
    /// sample is rejected rather than trusted.
    /// </summary>
    public static readonly TimeSpan FutureSkewTolerance = TimeSpan.FromSeconds(60);

    public static void MapDriverEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/state", HandleGetStateAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-online", HandleGoOnlineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-offline", HandleGoOfflineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/location", HandleLocationAsync).RequireAuthorization("Driver");
    }

    public sealed record GoOnlineBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId,
        double Lat,
        double Lon,
        DateTime CapturedAt,
        double? AccuracyMeters);

    public sealed record GoOfflineBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId);

    public sealed record LocationBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId,
        double Lat,
        double Lon,
        DateTime CapturedAt,
        double? AccuracyMeters);

    private static async Task<IResult> HandleGetStateAsync(
        HttpContext http,
        IConnectionMultiplexer mux,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
        {
            return Results.Unauthorized();
        }

        var state = await ReadStateAsync(mux, driverId, ct).ConfigureAwait(false);
        if (state is null)
        {
            return Results.NotFound(new { code = "DRIVER_UNKNOWN", message = "No Driver state is recorded for this identity." });
        }

        return Results.Ok(state);
    }

    private static async Task<IResult> HandleGoOnlineAsync(
        HttpContext http,
        GoOnlineBody? body,
        IConnectionMultiplexer mux,
        DriverProjectionUpdater updater,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
        {
            return Results.Unauthorized();
        }

        if (body is null || string.IsNullOrWhiteSpace(body.DeviceSessionId) || string.IsNullOrWhiteSpace(body.MessageId))
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "deviceSessionId and messageId are required." });
        }

        var sample = new LocationSample(
            body.MessageId, body.DeviceSessionId, body.SequenceNo,
            body.CapturedAt, body.Lat, body.Lon, body.AccuracyMeters);

        if (!LocationValidator.IsValid(sample))
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location sample is invalid." });
        }

        var now = DateTime.UtcNow;
        if (sample.CapturedAt > now + FutureSkewTolerance)
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location timestamp is too far in the future." });
        }

        bool fresh = now - sample.CapturedAt.ToUniversalTime() <= GoOnlineFixMaxAge;
        if (!fresh)
        {
            return Results.Conflict(new { code = "STALE_FIX", message = "The location fix is too old to authorize GoOnline." });
        }

        var current = await ReadProjectionAsync(mux, driverId, ct).ConfigureAwait(false);
        var aggregate = new DriverAggregate(driverId, current.Status, current.Version);
        if (!aggregate.TryGoOnline(locationValidAndFresh: true))
        {
            return Results.Conflict(new { code = "STATE_CONFLICT", message = $"GoOnline is not legal from {current.Status} (v{current.Version})." });
        }

        ProjectionOutcome outcome;
        try
        {
            outcome = await updater.UpdateAsync(driverId, DriverStatus.Available, aggregate.Version, sample, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException or InvalidOperationException)
        {
            return Results.Json(
                new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the transition was not recorded." },
                statusCode: StatusCodes.Status503ServiceUnavailable);
        }

        if (outcome.Result == ProjectionResult.Applied)
        {
            return Results.Ok(ToContract(driverId, DriverStatus.Available, aggregate.Version));
        }

        if (outcome.Result == ProjectionResult.IgnoredAsStale ||
            outcome.Result == ProjectionResult.RejectedNotAvailable)
        {
            return Results.Conflict(new { code = "STATE_CONFLICT", message = "A newer Driver revision already exists; refetch state." });
        }

        return Results.Json(
            new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the transition was not recorded." },
            statusCode: StatusCodes.Status503ServiceUnavailable);
    }

    private static async Task<IResult> HandleGoOfflineAsync(
        HttpContext http,
        GoOfflineBody? body,
        IConnectionMultiplexer mux,
        DriverProjectionUpdater updater,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
        {
            return Results.Unauthorized();
        }

        if (body is null || string.IsNullOrWhiteSpace(body.DeviceSessionId) || string.IsNullOrWhiteSpace(body.MessageId))
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "deviceSessionId and messageId are required." });
        }

        if (body.SequenceNo < 0)
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "sequenceNo must be non-negative." });
        }

        var current = await ReadProjectionAsync(mux, driverId, ct).ConfigureAwait(false);
        if (current.Status == DriverStatus.Offline)
        {
            // Idempotent same-state read: already offline is success without a write.
            return Results.Ok(ToContract(driverId, DriverStatus.Offline, current.Version));
        }

        var aggregate = new DriverAggregate(driverId, current.Status, current.Version);
        if (!aggregate.TryGoOffline())
        {
            return Results.Conflict(new { code = "STATE_CONFLICT", message = $"GoOffline is not legal from {current.Status} (v{current.Version})." });
        }

        // OFFLINE always removes GEO membership server-side; coordinates are
        // not authoritative here, so the last indexed position is reused and
        // (0,0) is used only when no position was ever indexed.
        var position = await mux.GetDatabase().GeoPositionAsync(
            RedisProjectionFunction.CandidatesGeoKey, driverId).ConfigureAwait(false);
        var sample = new LocationSample(
            body.MessageId, body.DeviceSessionId, body.SequenceNo,
            DateTime.UtcNow, position?.Latitude ?? 0, position?.Longitude ?? 0, null);

        ProjectionOutcome outcome;
        try
        {
            outcome = await updater.UpdateAsync(driverId, DriverStatus.Offline, aggregate.Version, sample, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException or InvalidOperationException)
        {
            return Results.Json(
                new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the transition was not recorded." },
                statusCode: StatusCodes.Status503ServiceUnavailable);
        }

        if (outcome.Result == ProjectionResult.Applied)
        {
            return Results.Ok(ToContract(driverId, DriverStatus.Offline, aggregate.Version));
        }

        if (outcome.Result == ProjectionResult.IgnoredAsStale ||
            outcome.Result == ProjectionResult.RejectedNotAvailable)
        {
            return Results.Conflict(new { code = "STATE_CONFLICT", message = "A newer Driver revision already exists; refetch state." });
        }

        return Results.Json(
            new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the transition was not recorded." },
            statusCode: StatusCodes.Status503ServiceUnavailable);
    }

    private static async Task<IResult> HandleLocationAsync(
        HttpContext http,
        LocationBody? body,
        IConnectionMultiplexer mux,
        DriverProjectionUpdater updater,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
        {
            return Results.Unauthorized();
        }

        if (body is null || string.IsNullOrWhiteSpace(body.DeviceSessionId) || string.IsNullOrWhiteSpace(body.MessageId))
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "deviceSessionId and messageId are required." });
        }

        var sample = new LocationSample(
            body.MessageId, body.DeviceSessionId, body.SequenceNo,
            body.CapturedAt, body.Lat, body.Lon, body.AccuracyMeters);

        if (!LocationValidator.IsValid(sample))
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location sample is invalid." });
        }

        if (sample.CapturedAt > DateTime.UtcNow + FutureSkewTolerance)
        {
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location timestamp is too far in the future." });
        }

        var current = await ReadProjectionAsync(mux, driverId, ct).ConfigureAwait(false);
        if (current.Status != DriverStatus.Available)
        {
            return Results.Conflict(new { code = "STATE_CONFLICT", message = $"Location upload requires AVAILABLE state; current is {current.Status}." });
        }

        // Same-version location advance: the atomic function applies the
        // sample only when it is genuinely newer per the freshness ordering;
        // duplicates and reordereds are IgnoredAsStale, never errors.
        ProjectionOutcome outcome;
        try
        {
            outcome = await updater.UpdateAsync(driverId, DriverStatus.Available, current.Version, sample, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException or InvalidOperationException)
        {
            return Results.Json(
                new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the sample was not recorded." },
                statusCode: StatusCodes.Status503ServiceUnavailable);
        }

        return outcome.Result switch
        {
            ProjectionResult.Applied => Results.Ok(new
            {
                code = "APPLIED",
                state = ToContract(driverId, DriverStatus.Available, current.Version),
            }),
            ProjectionResult.IgnoredAsStale => Results.Ok(new
            {
                code = "IGNORED_AS_STALE",
                state = ToContract(driverId, DriverStatus.Available, current.Version),
            }),
            ProjectionResult.RejectedNotAvailable => Results.Conflict(new
            {
                code = "STATE_CONFLICT",
                message = "Driver is no longer AVAILABLE; location rejected. Refetch state.",
            }),
            _ => Results.Json(
                new { code = "PROJECTION_DEGRADED", message = "The projection is unavailable; the sample was not recorded." },
                statusCode: StatusCodes.Status503ServiceUnavailable),
        };
    }

    private sealed record CurrentProjection(DriverStatus Status, int Version);

    private static async Task<CurrentProjection> ReadProjectionAsync(
        IConnectionMultiplexer mux, string driverId, CancellationToken ct)
    {
        HashEntry[] hash;
        try
        {
            hash = await mux.GetDatabase().HashGetAllAsync(
                RedisProjectionFunction.MetaKey(driverId)).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException)
        {
            // A projection read failure degrades to unknown revision 0/OFFLINE
            // only for guard evaluation; writes still go through the atomic
            // function, which rejects stale versions server-side. Callers
            // surface Degraded on write failure rather than trusting this.
            return new CurrentProjection(DriverStatus.Offline, 0);
        }

        if (hash.Length == 0)
        {
            return new CurrentProjection(DriverStatus.Offline, 0);
        }

        DriverStatus status = DriverStatus.Offline;
        int version = 0;
        foreach (var entry in hash)
        {
            var name = (string?)entry.Name;
            var value = (string?)entry.Value;
            if (string.Equals(name, "derivedStatus", StringComparison.Ordinal) && !string.IsNullOrWhiteSpace(value))
            {
                status = value switch
                {
                    "AVAILABLE" => DriverStatus.Available,
                    "RESERVED" => DriverStatus.Reserved,
                    "ON_TRIP" => DriverStatus.OnTrip,
                    _ => DriverStatus.Offline,
                };
            }
            else if (string.Equals(name, "aggregateVersion", StringComparison.Ordinal)
                && int.TryParse(value, NumberStyles.Integer, CultureInfo.InvariantCulture, out var v) && v >= 0)
            {
                version = v;
            }
        }

        return new CurrentProjection(status, version);
    }

    private static async Task<DriverStateContract?> ReadStateAsync(
        IConnectionMultiplexer mux, string driverId, CancellationToken ct)
    {
        HashEntry[] hash;
        try
        {
            hash = await mux.GetDatabase().HashGetAllAsync(
                RedisProjectionFunction.MetaKey(driverId)).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is RedisException or OperationCanceledException)
        {
            return null;
        }

        if (hash.Length == 0)
        {
            return null;
        }

        var current = await ReadProjectionAsync(mux, driverId, ct).ConfigureAwait(false);
        return ToContract(driverId, current.Status, current.Version);
    }

    private static DriverStateContract ToContract(string driverId, DriverStatus status, int version) =>
        new(driverId, status.ToString().ToUpperInvariant(), version, null, null);
}
