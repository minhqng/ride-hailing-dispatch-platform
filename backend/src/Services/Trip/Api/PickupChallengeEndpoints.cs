using RideHailing.Security;
using Trip.Application;

namespace Trip.Api;

/// <summary>
/// W12 pickup-challenge surface. The Rider reads the current clear PIN only
/// through this authenticated, ownership-scoped endpoint; the Driver verifies
/// it. Neither endpoint logs the PIN or accepts a client-supplied assignment.
/// </summary>
public static class PickupChallengeEndpoints
{
    public sealed record VerifyBody(Guid ChallengeId, string? Pin);

    public static void MapPickupChallengeEndpoints(this WebApplication app)
    {
        app.MapGet("/rides/{tripId:guid}/pickup-challenge", ReadRiderPinAsync)
            .RequireAuthorization("Rider");
        app.MapPost("/driver/rides/{tripId:guid}/pickup/verify", VerifyAsync)
            .RequireAuthorization("Driver");
    }

    private static async Task<IResult> ReadRiderPinAsync(Guid tripId, HttpContext h,
        PickupChallengeService service, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(h.User, out var riderId))
            return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        var result = await service.GetRiderPinAsync(tripId, riderId, DateTime.UtcNow, ct);
        return result.Status switch
        {
            PickupPinReadStatus.Found => Results.Ok(new
            {
                challengeId = result.ChallengeId,
                pin = result.Pin,
                expiresAt = result.ExpiresAt,
                state = result.State
            }),
            PickupPinReadStatus.NotFound => Error(h, 404, "PICKUP_CHALLENGE_NOT_FOUND", RetryDirectives.DoNotRetry, tripId),
            PickupPinReadStatus.Inactive => Error(h, 409, "PICKUP_CHALLENGE_INACTIVE", RetryDirectives.RefreshResource, tripId),
            PickupPinReadStatus.Expired => Error(h, 410, "PICKUP_CHALLENGE_EXPIRED", RetryDirectives.RefreshResource, tripId),
            PickupPinReadStatus.Revoked => Error(h, 410, "PICKUP_CHALLENGE_REVOKED", RetryDirectives.RefreshResource, tripId),
            _ => Error(h, 503, "PICKUP_CHALLENGE_UNAVAILABLE", RetryDirectives.RetrySameCommand, tripId)
        };
    }

    private static async Task<IResult> VerifyAsync(Guid tripId, VerifyBody body, HttpContext h,
        PickupChallengeService service, DriverAuthorityClient driver, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body.ChallengeId == Guid.Empty || string.IsNullOrWhiteSpace(body.Pin))
            return Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry, tripId);
        try
        {
            var assignment = await driver.AssignmentAsync(actor, ct);
            if (assignment is null || !RuntimeAuthentication.SessionMatches(h.User, assignment.SessionEpoch, assignment.SessionId))
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction, tripId);
            if (assignment.TripId != tripId || assignment.Status != "RESERVED")
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource, tripId);

            var result = await service.VerifyAsync(tripId, actor, body.ChallengeId, body.Pin!, DateTime.UtcNow, ct);
            return result.Status switch
            {
                PickupVerifyStatus.Verified or PickupVerifyStatus.ReplayVerified => Results.Ok(new
                {
                    verified = true,
                    challengeId = result.ChallengeId,
                    state = "VERIFIED"
                }),
                PickupVerifyStatus.InvalidPin => Results.Json(new
                {
                    code = "PICKUP_PIN_INVALID",
                    message = "The pickup PIN is incorrect.",
                    retryDirective = RetryDirectives.RetrySameCommand,
                    remainingAttempts = result.RemainingAttempts,
                    resourceId = tripId,
                    correlationId = h.TraceIdentifier
                }, statusCode: 400),
                PickupVerifyStatus.Locked => Results.Json(new
                {
                    code = "PICKUP_PIN_LOCKED",
                    message = "Too many incorrect attempts; wait before retrying.",
                    retryDirective = RetryDirectives.RefreshResource,
                    retryAfterSeconds = (int?)result.RetryAfter?.TotalSeconds,
                    resourceId = tripId,
                    correlationId = h.TraceIdentifier
                }, statusCode: 423),
                PickupVerifyStatus.Expired => Error(h, 410, "PICKUP_CHALLENGE_EXPIRED", RetryDirectives.RefreshResource, tripId),
                PickupVerifyStatus.Revoked => Error(h, 410, "PICKUP_CHALLENGE_REVOKED", RetryDirectives.RefreshResource, tripId),
                PickupVerifyStatus.StaleAssignment => Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource, tripId),
                PickupVerifyStatus.NotFound => Error(h, 404, "PICKUP_CHALLENGE_NOT_FOUND", RetryDirectives.DoNotRetry, tripId),
                PickupVerifyStatus.Invalid => Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry, tripId),
                _ => Error(h, 503, "PICKUP_VERIFICATION_UNAVAILABLE", RetryDirectives.RetrySameCommand, tripId)
            };
        }
        catch (Exception ex) when (!ct.IsCancellationRequested &&
            ex is HttpRequestException or TaskCanceledException or System.Text.Json.JsonException)
        {
            return Error(h, 503, "DEPENDENCY_UNAVAILABLE", RetryDirectives.RetrySameCommand, tripId);
        }
    }

    private static IResult Error(HttpContext h, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(code,
            code switch
            {
                "PICKUP_CHALLENGE_NOT_FOUND" => "No current pickup challenge exists for this ride.",
                "PICKUP_CHALLENGE_EXPIRED" => "The pickup challenge expired; refresh the ride.",
                "PICKUP_CHALLENGE_REVOKED" => "The pickup challenge was revoked by a newer assignment.",
                "PICKUP_CHALLENGE_INACTIVE" => "The ride is not in a pickup-verification state.",
                "STALE_ASSIGNMENT" => "The ride assignment changed; refresh the current ride.",
                "DRIVER_SESSION_INVALID" => "The Driver session is no longer current.",
                _ => "Pickup verification is unavailable; retry the same operation."
            }, retry, resourceId, h.TraceIdentifier), statusCode: status);
}
