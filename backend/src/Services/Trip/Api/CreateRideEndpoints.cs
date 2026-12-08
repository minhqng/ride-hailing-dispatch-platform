using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Minimal production surface: POST /rides (CreateRide) + GET /rides/active
// (reconciliation lookup) + GET /rides/{tripId} (W05 canonical snapshot
// readback for lifecycle/assignment progress and Rider recovery refetch).
// Request bodies carry only Rider-controlled ride intent;
// riderId/tripId/state/Version/fare/Driver never come from the client. Rider
// identity comes from auth context; role Rider enforced; Trip reads are
// scoped to the authenticated Rider (cross-Rider access is 404, never 403
// leakage of existence beyond the envelope).
public static class CreateRideEndpoints
{
    public const string IdempotencyKeyHeader = "Idempotency-Key";

    public static void MapTripEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/{tripId:guid}/cancel", HandleCancelAsync).RequireAuthorization("Rider");
        app.MapPost("/rides", HandleCreateRideAsync).RequireAuthorization("Rider");
        app.MapGet("/rides/active", HandleGetActiveAsync).RequireAuthorization("Rider");
        app.MapGet("/rides/{tripId:guid}", HandleGetByIdAsync).RequireAuthorization("Rider");
    }

    public sealed record CancelBody(long ExpectedVersion);

    private static async Task<IResult> HandleCancelAsync(HttpContext http, Guid tripId,
        CancelBody body, CancelTripHandler handler, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        if (body.ExpectedVersion < 1)
            return BadRequest(http, ErrorCodes.ValidationFailed, "ExpectedVersion must be positive.");
        var result = await handler.HandleAsync(tripId, riderId, body.ExpectedVersion, ct);
        return result.Status switch
        {
            CancelTripStatus.Cancelled => Results.Ok(TripSnapshotDto.FromDomain(result.Snapshot!)),
            CancelTripStatus.NotFound => Results.NotFound(new ErrorEnvelope(
                ErrorCodes.ActiveTripNotFound, "The Trip does not exist for the Rider.",
                RetryDirectives.DoNotRetry, null, http.TraceIdentifier)),
            CancelTripStatus.Conflict => Results.Conflict(new ErrorEnvelope(
                "CANCEL_CONFLICT", "Ride advanced; refresh its current status.",
                RetryDirectives.RefreshResource, tripId, http.TraceIdentifier)),
            _ => Results.Json(new ErrorEnvelope("CANCEL_UNKNOWN", "Refetch this ride to confirm cancellation.",
                RetryDirectives.ReconcileExisting, tripId, http.TraceIdentifier), statusCode: 503)
        };
    }

    private static async Task<IResult> HandleCreateRideAsync(
        HttpContext http,
        CreateRideBody? body,
        TripDbContext db,
        CreateRideHandler handler,
        CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
        {
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        }

        if (!RiderIdentity.IsInRiderRole(http.User))
        {
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");
        }

        if (body?.Pickup is null || body?.Dropoff is null)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed, "Pickup and dropoff are required.");
        }

        IReadOnlyList<GeoPoint> stops;
        try
        {
            if (body.Stops is { Count: > TripStops.MaxStops })
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    $"At most {TripStops.MaxStops} stops are allowed.");
            }

            if (body.Stops is { Count: > 0 } requested)
            {
                if (requested.Any(stop => stop is null))
                {
                    return BadRequest(http, ErrorCodes.ValidationFailed,
                        "Each stop requires a latitude/longitude point.");
                }

                stops = requested
                    .Select(stop => new GeoPoint(stop.Latitude, stop.Longitude))
                    .ToArray();
            }
            else
            {
                stops = Array.Empty<GeoPoint>();
            }
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed, ex.Message);
        }

        var key = http.Request.Headers[IdempotencyKeyHeader].FirstOrDefault();
        var result = await handler.HandleAsync(
            riderId,
            key ?? string.Empty,
            body.Pickup.Latitude, body.Pickup.Longitude,
            body.Dropoff.Latitude, body.Dropoff.Longitude,
            DateTime.UtcNow, body.ServiceTier, body.PaymentMethod, body.QuoteId,
            ct, body.PromoCode, stops).ConfigureAwait(false);

        return result.Status switch
        {
            CreateRideStatus.Created when result.Trip is not null =>
                Results.Created($"/rides/{result.Trip.TripId}", TripSnapshotDto.FromDomain(result.Trip)),
            CreateRideStatus.Replay when result.Trip is not null =>
                Results.Ok(TripSnapshotDto.FromDomain(result.Trip)),
            CreateRideStatus.ValidationFailure =>
                BadRequest(http, ErrorCodes.ValidationFailed, result.ValidationMessage ?? "The request is invalid."),
            CreateRideStatus.QuoteRejected =>
                BadRequest(http, result.ErrorCode ?? ErrorCodes.QuoteInvalid,
                    result.ValidationMessage ?? "The quote is invalid."),
            CreateRideStatus.PricingRejected =>
                BadRequest(http, result.ErrorCode ?? ErrorCodes.ValidationFailed,
                    result.ValidationMessage ?? "The request could not be priced."),
            CreateRideStatus.PricingUnavailable =>
                Results.Json(new ErrorEnvelope(
                    result.ErrorCode ?? ErrorCodes.RouteUnavailable,
                    result.ValidationMessage ?? "A route could not be calculated; retry the request.",
                    RetryDirectives.RetrySameCommand,
                    null,
                    http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable),
            CreateRideStatus.IdempotencyConflict =>
                Results.Conflict(new ErrorEnvelope(
                    ErrorCodes.IdempotencyConflict,
                    "The Idempotency-Key was already used with a different request.",
                    RetryDirectives.DoNotRetry,
                    result.ConflictingTripId,
                    http.TraceIdentifier)),
            CreateRideStatus.ActiveTripConflict =>
                Results.Conflict(new ErrorEnvelope(
                    ErrorCodes.ActiveTripConflict,
                    "The Rider already has an active Trip.",
                    RetryDirectives.RefreshResource,
                    result.ConflictingTripId,
                    http.TraceIdentifier)),
            _ => InfrastructureFailure(http),
        };
    }

    private static async Task<IResult> HandleGetActiveAsync(
        HttpContext http, TripDbContext db, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
        {
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        }

        if (!RiderIdentity.IsInRiderRole(http.User))
        {
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");
        }

        var record = await db.Trips
            .AsNoTracking()
            .Where(r => r.RiderId == riderId &&
                r.State != "COMPLETED" && r.State != "CANCELLED" && r.State != "MATCH_FAILED")
            .OrderByDescending(r => r.CreatedAt)
            .FirstOrDefaultAsync(ct)
            .ConfigureAwait(false);

        if (record is null)
        {
            return Results.NotFound(new ErrorEnvelope(
                ErrorCodes.ActiveTripNotFound,
                "No active Trip exists for the Rider.",
                RetryDirectives.DoNotRetry,
                null,
                http.TraceIdentifier));
        }

        try
        {
            return Results.Ok(await SnapshotAsync(db, record, ct));
        }
        catch (TripDataException)
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleGetByIdAsync(
        HttpContext http, Guid tripId, TripDbContext db, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
        {
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        }

        if (!RiderIdentity.IsInRiderRole(http.User))
        {
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");
        }

        var record = await db.Trips
            .AsNoTracking()
            .SingleOrDefaultAsync(r => r.TripId == tripId, ct)
            .ConfigureAwait(false);

        // Scoped to the authenticated Rider: a foreign Trip is indistinguishable
        // from a missing Trip (no cross-Rider existence leak beyond the stable
        // envelope). Terminal Trips remain readable for receipt/history.
        if (record is null || !string.Equals(record.RiderId, riderId, StringComparison.Ordinal))
        {
            return Results.NotFound(new ErrorEnvelope(
                ErrorCodes.ActiveTripNotFound,
                "The Trip does not exist for the Rider.",
                RetryDirectives.DoNotRetry,
                null,
                http.TraceIdentifier));
        }

        try
        {
            return Results.Ok(await SnapshotAsync(db, record, ct));
        }
        catch (TripDataException)
        {
            return InfrastructureFailure(http);
        }
    }

    internal static async Task<TripSnapshotDto> SnapshotAsync(TripDbContext db, TripRecord record, CancellationToken ct)
    {
        var (state, expiresAt) = await PickupChallengeService.GetStateAsync(db, record.CurrentPickupChallengeId, ct);
        var cashCollectedAt = string.Equals(record.State, "COMPLETED", StringComparison.Ordinal) &&
            string.Equals(record.PaymentMethod, "CASH", StringComparison.Ordinal)
                ? record.CashCollectedAt
                : null;
        return TripSnapshotDto.FromDomain(TripMapper.ToDomain(record)) with
        {
            PickupVerificationState = state,
            PickupPinExpiresAt = expiresAt,
            CashCollected = cashCollectedAt is not null,
            CashCollectedAt = cashCollectedAt,
        };
    }

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));

    private static IResult Unauthorized(HttpContext http, string code, string message) =>
        Results.Json(
            new ErrorEnvelope(
                code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status401Unauthorized);

    private static IResult Forbidden(HttpContext http, string code, string message) =>
        Results.Json(
            new ErrorEnvelope(
                code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status403Forbidden);

    private static IResult InfrastructureFailure(HttpContext http) =>
        Results.Json(
            new ErrorEnvelope(
                ErrorCodes.InfrastructureError,
                "The operation could not be completed.",
                RetryDirectives.RetrySameCommand,
                null,
                http.TraceIdentifier),
            statusCode: StatusCodes.Status500InternalServerError);
}
