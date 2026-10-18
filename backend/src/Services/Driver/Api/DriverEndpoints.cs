using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;

namespace Driver.Api;

/// <summary>
/// Authenticated Driver HTTP boundary. Lifecycle truth is read and committed
/// in the Driver PostgreSQL authority; Redis is used only after commit for a
/// rebuildable projection and never supplies an expected aggregate version.
/// </summary>
public static class DriverEndpoints
{
    public static readonly TimeSpan FutureSkewTolerance = GoOnlineService.FutureSkewTolerance;

    public static void MapDriverEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/state", HandleGetStateAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-online", HandleGoOnlineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-offline", HandleGoOfflineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/location", HandleLocationAsync).RequireAuthorization("Driver");
    }

    // Android wire DTOs remain unchanged.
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
        IServiceProvider services,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
            return Results.Unauthorized();

        var reader = services.GetService<DriverStateReader>();
        if (reader is null)
            return AuthorityUnavailable();

        var outcome = await reader.ReadAsync(driverId, ct).ConfigureAwait(false);
        return outcome switch
        {
            DriverStateReadOutcome.Found state => Results.Ok(ToContract(state)),
            DriverStateReadOutcome.NotFound => Results.NotFound(UnknownDriver()),
            DriverStateReadOutcome.DependencyUnavailable => AuthorityUnavailable(),
            _ => Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The Driver identity is invalid." }),
        };
    }

    private static async Task<IResult> HandleGoOnlineAsync(
        HttpContext http,
        GoOnlineBody? body,
        IServiceProvider services,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
            return Results.Unauthorized();
        if (!TryCreateLocation(body, out var sample, out var invalid))
            return invalid!;

        var service = services.GetService<GoOnlineService>();
        if (service is null)
            return AuthorityUnavailable();

        var outcome = await service.GoOnlineAsync(new GoOnlineRequest(driverId, sample!), ct).ConfigureAwait(false);
        return outcome switch
        {
            GoOnlineOutcome.WentOnline success => AuthoritativeOk(
                http, ToContract(success.DriverId, DriverStatus.Available, success.Version, null, null), success.Projection),
            GoOnlineOutcome.ReplayAlreadyOnline replay => Results.Ok(
                ToContract(replay.DriverId, DriverStatus.Available, replay.Version, null, null)),
            GoOnlineOutcome.NotFound => Results.NotFound(UnknownDriver()),
            GoOnlineOutcome.StaleFix => Results.Conflict(new { code = "STALE_FIX", message = "The location fix is too old to authorize GoOnline." }),
            GoOnlineOutcome.StaleCommand stale => Results.Conflict(new { code = "STALE_COMMAND", message = stale.Reason }),
            GoOnlineOutcome.StateConflict conflict => Results.Conflict(new
            {
                code = "STATE_CONFLICT",
                message = $"GoOnline is not legal from {conflict.CurrentStatus} (v{conflict.CurrentVersion}).",
            }),
            GoOnlineOutcome.ValidationFailure failure => Results.BadRequest(new { code = "VALIDATION_FAILED", message = failure.Reason }),
            GoOnlineOutcome.CommitOutcomeUnknown => CommitUnknown(),
            GoOnlineOutcome.DependencyUnavailable => AuthorityUnavailable(),
            _ => Results.Json(new { code = "DRIVER_OPERATION_UNAVAILABLE", message = "The Driver authority could not decide this command." }, statusCode: StatusCodes.Status503ServiceUnavailable),
        };
    }

    private static async Task<IResult> HandleGoOfflineAsync(
        HttpContext http,
        GoOfflineBody? body,
        IServiceProvider services,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
            return Results.Unauthorized();
        if (body is null || string.IsNullOrWhiteSpace(body.DeviceSessionId) ||
            string.IsNullOrWhiteSpace(body.MessageId) || body.SequenceNo < 0)
        {
            return Results.BadRequest(new
            {
                code = "VALIDATION_FAILED",
                message = "deviceSessionId, messageId and non-negative sequenceNo are required.",
            });
        }

        var service = services.GetService<GoOfflineService>();
        if (service is null)
            return AuthorityUnavailable();

        var outcome = await service.GoOfflineCurrentAsync(
            new DriverLifecycleCommand(driverId, body.DeviceSessionId, body.SequenceNo, body.MessageId), ct)
            .ConfigureAwait(false);
        return outcome switch
        {
            GoOfflineOutcome.WentOffline success => AuthoritativeOk(
                http, ToContract(success.DriverId, DriverStatus.Offline, success.Version, null, null), success.Projection),
            GoOfflineOutcome.AlreadyOffline replay => Results.Ok(
                ToContract(replay.DriverId, DriverStatus.Offline, replay.Version, null, null)),
            GoOfflineOutcome.NotFound => Results.NotFound(UnknownDriver()),
            GoOfflineOutcome.StaleCommand stale => Results.Conflict(new { code = "STALE_COMMAND", message = stale.Reason }),
            GoOfflineOutcome.NotAvailable blocked => Results.Conflict(new
            {
                code = "STATE_CONFLICT",
                message = $"GoOffline is not legal from {blocked.Reason}.",
            }),
            GoOfflineOutcome.VersionConflict conflict => Results.Conflict(new
            {
                code = "STATE_CONFLICT",
                message = $"GoOffline expected a stale Driver version; current is v{conflict.CurrentVersion}.",
            }),
            GoOfflineOutcome.ValidationFailure failure => Results.BadRequest(new { code = "VALIDATION_FAILED", message = failure.Reason }),
            GoOfflineOutcome.CommitOutcomeUnknown => CommitUnknown(),
            GoOfflineOutcome.DependencyUnavailable => AuthorityUnavailable(),
            _ => Results.Json(new { code = "DRIVER_OPERATION_UNAVAILABLE", message = "The Driver authority could not decide this command." }, statusCode: StatusCodes.Status503ServiceUnavailable),
        };
    }

    private static async Task<IResult> HandleLocationAsync(
        HttpContext http,
        LocationBody? body,
        IServiceProvider services,
        DriverProjectionUpdater updater,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
            return Results.Unauthorized();
        if (!TryCreateLocation(body, out var sample, out var invalid))
            return invalid!;
        if (sample!.CapturedAt.ToUniversalTime() > DateTime.UtcNow + FutureSkewTolerance)
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location timestamp is too far in the future." });

        var reader = services.GetService<DriverStateReader>();
        if (reader is null)
            return AuthorityUnavailable();
        var read = await reader.ReadAsync(driverId, ct).ConfigureAwait(false);
        if (read is DriverStateReadOutcome.NotFound)
            return Results.NotFound(UnknownDriver());
        if (read is DriverStateReadOutcome.DependencyUnavailable)
            return AuthorityUnavailable();
        if (read is not DriverStateReadOutcome.Found state)
            return Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The Driver identity is invalid." });

        if (state.Status != DriverStatus.Available)
        {
            return Results.Conflict(new
            {
                code = "STATE_CONFLICT",
                message = $"Location upload requires AVAILABLE state; current is {state.Status.ToString().ToUpperInvariant()}.",
            });
        }
        if (string.IsNullOrWhiteSpace(state.LifecycleSessionId) ||
            !string.Equals(state.LifecycleSessionId, sample.DeviceSessionId, StringComparison.Ordinal))
        {
            return Results.Conflict(new { code = "STALE_COMMAND", message = "Location session is not the current authoritative online session." });
        }
        // A release may make the row AVAILABLE without a GPS sample. A fix
        // captured before that authoritative transition cannot re-establish
        // eligibility after the release.
        if (sample.CapturedAt.ToUniversalTime() < state.UpdatedAt.ToUniversalTime())
        {
            return Results.Conflict(new { code = "STALE_FIX", message = "The location sample predates the current Driver state." });
        }

        var projection = await updater.UpdateAsync(driverId, state.Status, state.Version, sample, ct)
            .ConfigureAwait(false);
        var contract = ToContract(state);
        return projection.Result switch
        {
            ProjectionResult.Applied => Results.Ok(new { code = "APPLIED", state = contract }),
            ProjectionResult.IgnoredAsStale => Results.Ok(new { code = "IGNORED_AS_STALE", state = contract }),
            ProjectionResult.RejectedNotAvailable => Results.Conflict(new { code = "STATE_CONFLICT", message = "Driver is no longer AVAILABLE; refetch state." }),
            _ => Results.Json(new { code = "PROJECTION_DEGRADED", message = projection.Reason }, statusCode: StatusCodes.Status503ServiceUnavailable),
        };
    }

    private static bool TryCreateLocation(
        GoOnlineBody? body,
        out LocationSample? sample,
        out IResult? invalid) => TryCreateLocationCore(
            body?.DeviceSessionId, body?.SequenceNo, body?.MessageId, body?.Lat, body?.Lon,
            body?.CapturedAt, body?.AccuracyMeters, out sample, out invalid);

    private static bool TryCreateLocation(
        LocationBody? body,
        out LocationSample? sample,
        out IResult? invalid) => TryCreateLocationCore(
            body?.DeviceSessionId, body?.SequenceNo, body?.MessageId, body?.Lat, body?.Lon,
            body?.CapturedAt, body?.AccuracyMeters, out sample, out invalid);

    private static bool TryCreateLocationCore(
        string? session,
        long? sequence,
        string? message,
        double? lat,
        double? lon,
        DateTime? capturedAt,
        double? accuracy,
        out LocationSample? sample,
        out IResult? invalid)
    {
        sample = null;
        invalid = null;
        if (string.IsNullOrWhiteSpace(session) || string.IsNullOrWhiteSpace(message) ||
            sequence is null || lat is null || lon is null || capturedAt is null)
        {
            invalid = Results.BadRequest(new { code = "VALIDATION_FAILED", message = "deviceSessionId, sequenceNo, messageId and location are required." });
            return false;
        }

        sample = new LocationSample(message, session, sequence.Value, capturedAt.Value, lat.Value, lon.Value, accuracy);
        if (!LocationValidator.IsValid(sample))
        {
            invalid = Results.BadRequest(new { code = "VALIDATION_FAILED", message = "The location sample is invalid." });
            return false;
        }
        return true;
    }

    private static IResult AuthoritativeOk(HttpContext http, DriverStateContract state, ReservationProjectionOutcome projection)
    {
        // The body remains Android-compatible. Projection degradation is a
        // separately observable post-commit condition, never a false claim
        // about the committed PostgreSQL transition.
        http.Response.Headers["X-Driver-Projection"] = projection.Result == ReservationProjectionResult.Applied
            ? "applied"
            : "degraded";
        return Results.Ok(state);
    }

    private static IResult AuthorityUnavailable() => Results.Json(
        new { code = "AUTHORITATIVE_STATE_UNAVAILABLE", message = "Driver state authority is unavailable; refetch before retrying." },
        statusCode: StatusCodes.Status503ServiceUnavailable);

    private static IResult CommitUnknown() => Results.Json(
        new { code = "UNKNOWN_COMMIT", message = "The Driver command may have committed; refetch authoritative state before retrying.", retryDirective = "RECONCILE_EXISTING" },
        statusCode: StatusCodes.Status503ServiceUnavailable);

    private static object UnknownDriver() => new { code = "DRIVER_UNKNOWN", message = "No authorized Driver row exists for this identity." };

    private static DriverStateContract ToContract(DriverStateReadOutcome.Found state) => ToContract(
        state.DriverId,
        state.Status,
        state.Version,
        state.CurrentTripId,
        state.CurrentReservationId);

    private static DriverStateContract ToContract(
        string driverId,
        DriverStatus status,
        int version,
        Guid? currentTripId,
        Guid? currentReservationId) => new(
            driverId,
            status.ToString().ToUpperInvariant(),
            version,
            currentTripId?.ToString(),
            currentReservationId?.ToString());
}
