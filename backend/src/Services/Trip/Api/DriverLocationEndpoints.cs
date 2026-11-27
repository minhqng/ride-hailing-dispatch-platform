using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Rider map current-assignment location:
//   GET /rides/{tripId}/driver-location
//
// Trip owns ownership and assignment truth; coordinates come only from
// Driver's authoritative row through DriverAuthorityClient. A missing Trip and
// a foreign Trip are the same 404, and every unavailable location is a 404
// envelope instead of a default coordinate.
public static class DriverLocationEndpoints
{
    public static void MapDriverLocationEndpoints(this WebApplication app)
    {
        app.MapGet("/rides/{tripId:guid}/driver-location", HandleAsync)
            .RequireAuthorization("Rider");
    }

    private static async Task<IResult> HandleAsync(
        Guid tripId, HttpContext http, TripDbContext db,
        DriverAuthorityClient authority, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http);
        if (!RiderIdentity.IsInRiderRole(http.User))
            return Forbidden(http);

        TripRecord? record;
        try
        {
            record = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }

        // Foreign ownership is indistinguishable from a missing Trip so another
        // Rider's Trip is never disclosed.
        if (record is null ||
            !string.Equals(record.RiderId, riderId, StringComparison.Ordinal))
            return NotFound(http);

        if (!TryGetLiveDriverId(record, out var driverId))
            return LocationUnavailable();

        DriverLocationSnapshot? location;
        try
        {
            location = await authority.GetLocationAsync(driverId, ct);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested &&
            ex is HttpRequestException or TaskCanceledException or JsonException)
        {
            // Fail closed: authority uncertainty is never rendered as a
            // coordinate or as a claim that the Driver is elsewhere.
            return LocationUnavailable();
        }

        return location is null ? LocationUnavailable() : Results.Ok(location);
    }

    private static bool TryGetLiveDriverId(TripRecord record, out string driverId)
    {
        driverId = record.AssignedDriverId ?? string.Empty;
        if (string.IsNullOrWhiteSpace(driverId)) return false;

        try
        {
            return !TripStateRules.IsTerminal(TripStateRules.ParseCanonicalName(record.State));
        }
        catch (InvalidOperationException)
        {
            // Unknown persisted state fails closed.
            return false;
        }
    }

    private static IResult LocationUnavailable() =>
        Results.Json(new { code = "DRIVER_LOCATION_UNAVAILABLE" },
            statusCode: StatusCodes.Status404NotFound);

    private static bool IsUnavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is Npgsql.NpgsqlException or InvalidOperationException or TimeoutException);

    private static IResult NotFound(HttpContext http) =>
        Results.NotFound(new ErrorEnvelope(
            ErrorCodes.ActiveTripNotFound,
            "The Trip does not exist for the Rider.",
            RetryDirectives.DoNotRetry,
            null,
            http.TraceIdentifier));

    private static IResult Unauthorized(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.Unauthenticated,
            "Authentication is required.",
            RetryDirectives.ReauthOrUserAction,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status401Unauthorized);

    private static IResult Forbidden(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.Forbidden,
            "The Rider role is required.",
            RetryDirectives.ReauthOrUserAction,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status403Forbidden);

    private static IResult InfrastructureFailure(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.InfrastructureError,
            "The operation could not be completed.",
            RetryDirectives.RetrySameCommand,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status500InternalServerError);
}
