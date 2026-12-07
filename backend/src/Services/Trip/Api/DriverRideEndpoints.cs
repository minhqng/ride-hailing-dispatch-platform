using Trip.Application;

namespace Trip.Api;

// A-owned Driver-facing Trip command for Ride Rescue (W11).
//
// Documented contract (docs/02 §10.5): POST /rides/{tripId}/unable-to-pickup.
//
// Security: the endpoint requires the Driver role; driverId NEVER comes from
// the request body/query and is always the authenticated subject. The command
// must pin the current assignment's reservationId/matchingRound; the server
// still derives and verifies the canonical assignment from the Trip row, so
// a bare driverId can never prove rescue authority
// (docs/01 §1.4).
public static class DriverRideEndpoints
{
    /// <summary>
    /// Maps the Driver ride-command surface. The rescue command is the entry
    /// point of the replacement path: it moves a live Trip to RECOVERING, and
    /// only the replacement transport consumer can ever open the next matching
    /// round. DEC-W11-REPLACEMENT-TRANSPORT §6 ("Default deny on both sides")
    /// therefore exposes it only under the same
    /// <c>ReplacementTransport:Enabled</c> decision that maps the replacement
    /// authority endpoint. Other Driver ride commands are unconditional.
    /// </summary>
    public static void MapDriverRideEndpoints(this WebApplication app, bool replacementTransportEnabled)
    {
        ArgumentNullException.ThrowIfNull(app);
        if (replacementTransportEnabled)
        {
            app.MapPost("/rides/{tripId:guid}/unable-to-pickup", HandleUnableToPickupAsync)
                .RequireAuthorization("Driver");
        }
    }

    public sealed record UnableToPickupBody(
        long? ExpectedVersion,
        Guid ReservationId,
        int MatchingRound);

    private static async Task<IResult> HandleUnableToPickupAsync(
        HttpContext http, Guid tripId, UnableToPickupBody? body,
        RescueTripHandler handler, CancellationToken ct)
    {
        if (!TryGetDriver(http, out var driverId, out var failure)) return failure!;

        var result = await handler.HandleAsync(
            tripId,
            driverId,
            body?.ExpectedVersion,
            body?.ReservationId,
            body?.MatchingRound,
            DateTime.UtcNow,
            ct).ConfigureAwait(false);

        return result.Status switch
        {
            RescueTripStatus.Applied or RescueTripStatus.Replay when result.Snapshot is not null =>
                Results.Ok(TripSnapshotDto.FromDomain(result.Snapshot)),
            RescueTripStatus.NotFound => Results.NotFound(new ErrorEnvelope(
                ErrorCodes.ActiveTripNotFound,
                "The Trip does not exist.",
                RetryDirectives.DoNotRetry,
                null,
                http.TraceIdentifier)),
            RescueTripStatus.Invalid => BadRequest(http,
                "ReservationId and MatchingRound must identify the current assignment."),
            RescueTripStatus.Rejected => Results.Conflict(new ErrorEnvelope(
                ErrorCodes.RescueConflict,
                "This Driver is not the current pre-start assignment; refresh the ride.",
                RetryDirectives.RefreshResource,
                tripId,
                http.TraceIdentifier)),
            RescueTripStatus.VersionConflict => Results.Conflict(new ErrorEnvelope(
                ErrorCodes.RescueConflict,
                "Ride advanced; refresh its current status.",
                RetryDirectives.RefreshResource,
                tripId,
                http.TraceIdentifier)),
            RescueTripStatus.LimitReached => Results.Conflict(new ErrorEnvelope(
                ErrorCodes.RescueLimitReached,
                "This Trip already used its allowed rescue cycle.",
                RetryDirectives.DoNotRetry,
                tripId,
                http.TraceIdentifier)),
            _ => Results.Json(new ErrorEnvelope(
                ErrorCodes.RescueUnknown,
                "Refetch this ride to confirm the rescue state.",
                RetryDirectives.RefreshResource,
                tripId,
                http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable)
        };
    }

    private static bool TryGetDriver(HttpContext http, out string driverId, out IResult? failure)
    {
        driverId = string.Empty;
        failure = null;
        if (http.User.Identity?.IsAuthenticated != true ||
            string.IsNullOrWhiteSpace(DriverIdentity.GetDriverId(http.User)))
        {
            failure = Results.Json(new ErrorEnvelope(
                ErrorCodes.Unauthenticated,
                "Authentication is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status401Unauthorized);
            return false;
        }

        if (!DriverIdentity.IsInDriverRole(http.User))
        {
            failure = Results.Json(new ErrorEnvelope(
                ErrorCodes.Forbidden,
                "The Driver role is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status403Forbidden);
            return false;
        }

        driverId = DriverIdentity.GetDriverId(http.User)!;
        return true;
    }

    private static IResult BadRequest(HttpContext http, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            ErrorCodes.ValidationFailed,
            message,
            RetryDirectives.DoNotRetry,
            null,
            http.TraceIdentifier));
}
