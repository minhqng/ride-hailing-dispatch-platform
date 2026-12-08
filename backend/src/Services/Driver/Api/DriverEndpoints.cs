using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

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
        // The caller's own authoritative profile. Never another Driver's row.
        app.MapGet("/driver/profile", HandleOwnProfileAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-online", HandleGoOnlineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/go-offline", HandleGoOfflineAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/location", HandleLocationAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/session-recoveries", HandleRecoveryAsync).RequireAuthorization("Driver");
        app.MapGet("/driver/session-recoveries/{requestId:guid}", HandleRecoveryLookupAsync).RequireAuthorization("Driver");
        // Service-to-service current location read for Trip's Rider map. It is
        // read-only and scoped to Driver's own authority: unknown drivers and
        // rows without a complete location both fail closed as unavailable.
        app.MapGet("/internal/driver/{driverId}/location", HandleInternalLocationAsync)
            .RequireAuthorization("TripService");
        // Service-to-service Rider-visible profile read. Only configured
        // fields are returned; unknown drivers fail closed as unavailable.
        app.MapGet("/internal/driver/{driverId}/profile", HandleInternalProfileAsync)
            .RequireAuthorization("TripService");
        // service-to-service release surface for the Trip
        // cancellation cleanup executor. Same authorization boundary as the
        // Driver endpoints (authenticated, role-gated); the caller identity
        // is a cleanup service principal, never a Driver. The ReleaseDriver
        // fence below is the only writer of driver reservation state.
        // Production service identity and transport approval are still dependencies.
        // This route exercises the owned release authority only in development.
        if (app.Environment.IsDevelopment())
            app.MapPost("/internal/driver/release", HandleInternalReleaseAsync)
                .RequireAuthorization("CleanupExecutor");
    }

    // Android wire DTOs remain unchanged.
    public sealed record GoOnlineBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId,
        double Lat,
        double Lon,
        DateTime CapturedAt,
        double? AccuracyMeters,
        long SessionEpoch = 0);

    public sealed record GoOfflineBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId,
        long SessionEpoch = 0);

    public sealed record LocationBody(
        string? DeviceSessionId,
        long SequenceNo,
        string? MessageId,
        double Lat,
        double Lon,
        DateTime CapturedAt,
        double? AccuracyMeters,
        long SessionEpoch = 0);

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

        var outcome = await service.GoOnlineAsync(new GoOnlineRequest(driverId, sample!, body!.SessionEpoch), ct).ConfigureAwait(false);
        return outcome switch
        {
            GoOnlineOutcome.WentOnline success => AuthoritativeOk(
                http, ToContract(success.DriverId, DriverStatus.Available, success.Version, null, null, body!.SessionEpoch), success.Projection),
            GoOnlineOutcome.ReplayAlreadyOnline replay => Results.Ok(
                ToContract(replay.DriverId, DriverStatus.Available, replay.Version, null, null, body!.SessionEpoch)),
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
        if (body is null || body.SessionEpoch < 0 || string.IsNullOrWhiteSpace(body.DeviceSessionId) ||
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
            new DriverLifecycleCommand(driverId, body.DeviceSessionId, body.SequenceNo, body.MessageId, body.SessionEpoch), ct)
            .ConfigureAwait(false);
        return outcome switch
        {
            GoOfflineOutcome.WentOffline success => AuthoritativeOk(
                http, ToContract(success.DriverId, DriverStatus.Offline, success.Version, null, null, body.SessionEpoch), success.Projection),
            GoOfflineOutcome.AlreadyOffline replay => Results.Ok(
                ToContract(replay.DriverId, DriverStatus.Offline, replay.Version, null, null, body.SessionEpoch)),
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

    private static async Task<IResult> HandleRecoveryAsync(HttpContext http,
        DriverSessionRecoveryRequest body, IServiceProvider services, CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId)) return Results.Unauthorized();
        if (services.GetService<DbContextOptions<DriverDbContext>>() is null) return AuthorityUnavailable();
        var service = services.GetRequiredService<DriverSessionRecoveryService>();
        return RecoveryResult(await service.RecoverAsync(driverId, body, ct));
    }

    private static async Task<IResult> HandleRecoveryLookupAsync(HttpContext http,
        Guid requestId, IServiceProvider services, CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId)) return Results.Unauthorized();
        if (services.GetService<DbContextOptions<DriverDbContext>>() is null) return AuthorityUnavailable();
        return RecoveryResult(await services.GetRequiredService<DriverSessionRecoveryService>().LookupAsync(driverId, requestId, ct));
    }

    private static IResult RecoveryResult(DriverSessionRecoveryResult result) => result.Status switch
    {
        DriverSessionRecoveryStatus.Granted => Results.Ok(result.Grant),
        DriverSessionRecoveryStatus.NotFound => Results.NotFound(UnknownDriver()),
        DriverSessionRecoveryStatus.Conflict or DriverSessionRecoveryStatus.Retired => Results.Conflict(new
        {
            code = "SESSION_RECOVERY_CONFLICT", message = "Recovery expectation or grant is no longer current.", retryDirective = "REFRESH_RESOURCE"
        }),
        DriverSessionRecoveryStatus.Invalid => Results.BadRequest(new { code = "VALIDATION_FAILED", message = "A UUID requestId and non-negative expectedEpoch/expectedVersion are required." }),
        DriverSessionRecoveryStatus.Unknown => CommitUnknown(),
        _ => AuthorityUnavailable()
    };

    /// <summary>
    /// Read-only authoritative location for one Driver. The Trip service is the
    /// only caller; the response never invents coordinates and an incomplete
    /// row is indistinguishable from an unknown Driver.
    /// </summary>
    private static async Task<IResult> HandleInternalLocationAsync(
        string driverId, IServiceProvider services, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(driverId) || driverId.Length > 128)
            return DriverLocationUnavailable();

        var db = services.GetService<DriverDbContext>();
        if (db is null) return AuthorityUnavailable();

        var row = await db.Drivers.AsNoTracking()
            .Where(x => x.DriverId == driverId)
            .Select(x => new
            {
                x.DriverId,
                x.Status,
                x.LocationLat,
                x.LocationLon,
                x.LocationCapturedAt,
                x.LocationAccuracyMeters,
            })
            .SingleOrDefaultAsync(ct).ConfigureAwait(false);

        if (row?.LocationLat is not { } latitude ||
            row.LocationLon is not { } longitude ||
            row.LocationCapturedAt is not { } capturedAt ||
            !double.IsFinite(latitude) || !double.IsFinite(longitude) ||
            capturedAt == default)
            return DriverLocationUnavailable();

        return Results.Ok(new DriverLocationContract(
            row.DriverId, latitude, longitude, capturedAt,
            row.LocationAccuracyMeters, row.Status));
    }

    private static IResult DriverLocationUnavailable() =>
        Results.Json(new { code = "DRIVER_LOCATION_UNAVAILABLE" },
            statusCode: StatusCodes.Status404NotFound);

    /// <summary>
    /// Read-only authoritative profile for one Driver. The Trip service is the
    /// only caller; an unknown Driver is indistinguishable from one without a
    /// profile, and no name/vehicle/plate is ever synthesized.
    /// </summary>
    private static async Task<IResult> HandleInternalProfileAsync(
        string driverId, IServiceProvider services, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(driverId) || driverId.Length > 128)
            return DriverProfileUnavailable();

        var db = services.GetService<DriverDbContext>();
        if (db is null) return AuthorityUnavailable();

        var profile = await db.Drivers.AsNoTracking()
            .Where(x => x.DriverId == driverId)
            .Select(x => new DriverProfileContract(
                x.DriverId,
                x.DisplayName,
                x.VehicleModel,
                x.VehicleColor,
                x.VehiclePlate,
                x.Status))
            .SingleOrDefaultAsync(ct).ConfigureAwait(false);

        return profile is null ? DriverProfileUnavailable() : Results.Ok(profile);
    }

    /// <summary>
    /// Read-only authoritative profile for the authenticated Driver. The
    /// subject is taken only from the validated principal; a missing row is a
    /// stable 404 envelope. Trip-owned rating aggregates are null here because
    /// this service never reads another service's database.
    /// </summary>
    private static async Task<IResult> HandleOwnProfileAsync(
        HttpContext http, IServiceProvider services, CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
            return Results.Unauthorized();

        var db = services.GetService<DriverDbContext>();
        if (db is null) return AuthorityUnavailable();

        var row = await db.Drivers.AsNoTracking()
            .Where(x => x.DriverId == driverId)
            .Select(x => new
            {
                x.DriverId,
                x.DisplayName,
                x.VehicleModel,
                x.VehicleColor,
                x.VehiclePlate,
            })
            .SingleOrDefaultAsync(ct).ConfigureAwait(false);

        if (row is null)
            return Results.Json(new
            {
                code = "DRIVER_PROFILE_NOT_FOUND",
                message = "No authorized Driver row exists for this identity.",
            }, statusCode: StatusCodes.Status404NotFound);

        return Results.Ok(new DriverSelfProfileContract(
            row.DriverId,
            row.DisplayName,
            row.VehicleModel,
            row.VehicleColor,
            row.VehiclePlate,
            RatingAverage: null,
            RatingCount: null));
    }

    private static IResult DriverProfileUnavailable() =>
        Results.Json(new { code = "DRIVER_PROFILE_UNAVAILABLE" },
            statusCode: StatusCodes.Status404NotFound);

    private static async Task<IResult> HandleLocationAsync(HttpContext http, LocationBody? body,
        IServiceProvider services, CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId)) return Results.Unauthorized();
        if (!TryCreateLocation(body, out var sample, out var invalid)) return invalid!;
        if (services.GetService<DbContextOptions<DriverDbContext>>() is null) return AuthorityUnavailable();
        var result = await services.GetRequiredService<DriverLocationIngressService>()
            .AcceptAsync(driverId, sample!, body!.SessionEpoch, ct);
        return result.Status switch
        {
            DriverLocationIngressStatus.NotFound => Results.NotFound(UnknownDriver()),
            DriverLocationIngressStatus.Invalid => Results.BadRequest(new { code = "VALIDATION_FAILED", message = "Invalid location or session epoch." }),
            DriverLocationIngressStatus.Stale => Results.Conflict(new { code = "STALE_COMMAND", message = "Location session, sequence or fix is not current." }),
            DriverLocationIngressStatus.StaleFix => Results.Conflict(new { code = "STALE_FIX", message = "The location sample predates the current Driver state." }),
            DriverLocationIngressStatus.StateConflict => Results.Conflict(new { code = "STATE_CONFLICT", message = "Location upload requires AVAILABLE, ON_TRIP or RESERVED state." }),
            DriverLocationIngressStatus.Accepted when result.Projection!.Result == ProjectionResult.Applied => Results.Ok(new { code = "APPLIED", state = ToContract(result.State!) }),
            DriverLocationIngressStatus.Accepted when result.Projection!.Result == ProjectionResult.IgnoredAsStale => Results.Ok(new { code = "IGNORED_AS_STALE", state = ToContract(result.State!) }),
            DriverLocationIngressStatus.Accepted when result.Projection!.Result == ProjectionResult.RejectedNotAvailable => Results.Conflict(new { code = "STATE_CONFLICT", message = "Driver projection is no longer AVAILABLE; refetch authority." }),
            DriverLocationIngressStatus.Accepted => Results.Json(new { code = "PROJECTION_DEGRADED", message = result.Projection!.Reason }, statusCode: 503),
            _ => CommitUnknown()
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
        state.CurrentReservationId,
        state.SessionEpoch);

    private static DriverStateContract ToContract(
        string driverId,
        DriverStatus status,
        int version,
        Guid? currentTripId,
        Guid? currentReservationId,
        long sessionEpoch = 0) => new(
            driverId,
            status switch
            {
                DriverStatus.Offline => "OFFLINE",
                DriverStatus.Available => "AVAILABLE",
                DriverStatus.Reserved => "RESERVED",
                DriverStatus.OnTrip => "ON_TRIP",
                _ => throw new ArgumentOutOfRangeException(nameof(status), status, "Unknown driver status."),
            },
            version,
            currentTripId?.ToString(),
            currentReservationId?.ToString(), sessionEpoch);

    /// <summary>
    /// Cleanup executor release request. Identity is the exact (driver,
    /// reservation, trip) fence from the cancelling trip — never an expected
    /// version, matching the ReleaseDriverService doc.
    /// </summary>
    public sealed record InternalReleaseBody(
        Guid TripId,
        string DriverId,
        Guid ReservationId,
        string? ReleaseReason);

    public sealed record InternalReleaseOutcome(string Outcome, string? Detail);

    /// <summary>
    /// Service-surface release: same ReleaseDriverService guarded identity
    /// (exactly-one-row update, history fence, replay idempotence under the
    /// same (D,T,R)) regardless of who authenticated. 200 carries the
    /// authoritative verdict; 503 UNKNOWN_COMMIT keeps possible-commit
    /// semantics so callers reconcile the same identity. Errors never
    /// promise a zero durable effect.
    /// </summary>
    private static async Task<IResult> HandleInternalReleaseAsync(
        InternalReleaseBody request, IServiceProvider services, CancellationToken ct)
    {
        var service = services.GetService<ReleaseDriverService>();
        if (service is null) return AuthorityUnavailable();

        var outcome = await service.ReleaseAsync(new ReleaseDriverRequest(
            request.DriverId, request.TripId, request.ReservationId, request.ReleaseReason), ct);
        return outcome switch
        {
            ReleaseDriverOutcome.Released => Results.Ok(new InternalReleaseOutcome("Released", null)),
            ReleaseDriverOutcome.ReplayAlreadyReleased => Results.Ok(new InternalReleaseOutcome("ReplayAlreadyReleased", null)),
            ReleaseDriverOutcome.NotFound => Results.Ok(new InternalReleaseOutcome("NotFound", null)),
            ReleaseDriverOutcome.NotApplicable notApplicable => Results.Ok(new InternalReleaseOutcome("NotApplicable", notApplicable.Reason)),
            ReleaseDriverOutcome.StaleReservationConflict stale => Results.Json(
                new InternalReleaseOutcome("StaleReservationConflict", stale.Reason),
                statusCode: StatusCodes.Status409Conflict),
            ReleaseDriverOutcome.ValidationFailure invalid => Results.Json(
                new InternalReleaseOutcome("ValidationFailure", invalid.Reason),
                statusCode: StatusCodes.Status400BadRequest),
            ReleaseDriverOutcome.DependencyUnavailable => CommitUnknown(),
            _ => AuthorityUnavailable(),
        };
    }
}
