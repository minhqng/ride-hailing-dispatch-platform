using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Rider active-trip Driver profile:
//   GET /rides/{tripId}/driver-profile
//
// Trip owns ownership and assignment truth; the profile comes only from
// Driver's authoritative row through DriverAuthorityClient. A foreign Trip is
// indistinguishable from a missing Trip, and any unavailable profile is a 404
// envelope. Ratings are Trip-owned and aggregated as-is; no default score is
// ever manufactured.
public static class DriverProfileEndpoints
{
    public static void MapDriverProfileEndpoints(this WebApplication app)
    {
        app.MapGet("/rides/{tripId:guid}/driver-profile", HandleAsync)
            .RequireAuthorization("Rider");
    }

    public sealed record RideDriverProfileDto(
        string DriverId,
        string? DisplayName,
        string? VehicleModel,
        string? VehicleColor,
        string? VehiclePlate,
        double? RatingAverage,
        int RatingCount);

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
            return ProfileUnavailable();

        DriverProfileSnapshot? profile;
        try
        {
            profile = await authority.GetProfileAsync(driverId, ct);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested &&
            ex is HttpRequestException or TaskCanceledException or JsonException)
        {
            // Fail closed: authority uncertainty is never rendered as personal
            // or vehicle data.
            return ProfileUnavailable();
        }

        if (profile is null) return ProfileUnavailable();

        try
        {
            var stars = await db.Ratings.AsNoTracking()
                .Where(x => x.DriverId == driverId)
                .Select(x => x.Stars)
                .ToListAsync(ct);
            return Results.Ok(new RideDriverProfileDto(
                profile.DriverId,
                profile.DisplayName,
                profile.VehicleModel,
                profile.VehicleColor,
                profile.VehiclePlate,
                stars.Count == 0 ? null : stars.Average(),
                stars.Count));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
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

    private static IResult ProfileUnavailable() =>
        Results.Json(new { code = "DRIVER_PROFILE_UNAVAILABLE" },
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
