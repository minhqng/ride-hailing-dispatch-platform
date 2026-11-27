using Trip.Application;

namespace Trip.Api;

// Trip-scoped text chat between the owning Rider and the currently assigned
// Driver. All endpoints require an authenticated principal with a Rider or
// Driver role; ownership/assignment is re-derived from the Trip row, so a
// client-supplied senderRole is never trusted. Unrelated callers receive the
// same 404 envelope as a missing Trip.
public static class TripChatEndpoints
{
    public sealed record SendMessageBody(string? Body, string? ClientMessageId);

    public sealed record MarkReadBody(Guid? LastMessageId);

    public static void MapTripChatEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/{tripId:guid}/messages", SendAsync)
            .RequireAuthorization();
        app.MapGet("/rides/{tripId:guid}/messages", ReadAsync)
            .RequireAuthorization();
        app.MapPost("/rides/{tripId:guid}/messages/read", MarkReadAsync)
            .RequireAuthorization();
        app.MapGet("/rides/{tripId:guid}/messages/unread", UnreadAsync)
            .RequireAuthorization();
    }

    private static async Task<IResult> SendAsync(
        Guid tripId, SendMessageBody? body, HttpContext http,
        TripChatService chat, CancellationToken ct)
    {
        var actor = ResolveActor(http, out var error);
        if (error is not null) return error;

        var result = await chat.SendAsync(
            tripId, actor!, body?.Body, body?.ClientMessageId, ct);
        return result.Status switch
        {
            TripChatStatus.Ok => Results.Json(result.Message, statusCode: StatusCodes.Status201Created),
            TripChatStatus.Replayed => Results.Ok(result.Message),
            TripChatStatus.DuplicateKey => DuplicateKey(http, tripId),
            TripChatStatus.ValidationFailed => BadRequest(http, result.ValidationMessage!),
            TripChatStatus.NotFound => NotFound(http),
            TripChatStatus.Closed => Closed(http, tripId),
            TripChatStatus.RateLimited => RateLimited(http, tripId),
            _ => Unavailable(http, tripId)
        };
    }

    private static async Task<IResult> ReadAsync(
        Guid tripId, Guid? afterId, int? limit, HttpContext http,
        TripChatService chat, CancellationToken ct)
    {
        var actor = ResolveActor(http, out var error);
        if (error is not null) return error;

        var result = await chat.ReadAsync(
            tripId, actor!, afterId, limit ?? TripChatService.DefaultLimit, ct);
        return result.Status switch
        {
            TripChatStatus.Ok => Results.Ok(result.Page),
            TripChatStatus.ValidationFailed => BadRequest(http, result.ValidationMessage!),
            TripChatStatus.NotFound => NotFound(http),
            TripChatStatus.Closed => Closed(http, tripId),
            _ => Unavailable(http, tripId)
        };
    }

    private static async Task<IResult> MarkReadAsync(
        Guid tripId, MarkReadBody? body, HttpContext http,
        TripChatService chat, CancellationToken ct)
    {
        var actor = ResolveActor(http, out var error);
        if (error is not null) return error;

        var result = await chat.MarkReadAsync(tripId, actor!, body?.LastMessageId, ct);
        return result.Status switch
        {
            TripChatStatus.Ok => Results.Ok(result.Receipt),
            TripChatStatus.ValidationFailed => BadRequest(http, result.ValidationMessage!),
            TripChatStatus.NotFound => NotFound(http),
            TripChatStatus.Closed => Closed(http, tripId),
            _ => Unavailable(http, tripId)
        };
    }

    private static async Task<IResult> UnreadAsync(
        Guid tripId, HttpContext http, TripChatService chat, CancellationToken ct)
    {
        var actor = ResolveActor(http, out var error);
        if (error is not null) return error;

        var result = await chat.UnreadAsync(tripId, actor!, ct);
        return result.Status switch
        {
            TripChatStatus.Ok => Results.Ok(result.Unread),
            TripChatStatus.NotFound => NotFound(http),
            TripChatStatus.Closed => Closed(http, tripId),
            _ => Unavailable(http, tripId)
        };
    }

    private static TripChatActor? ResolveActor(HttpContext http, out IResult? error)
    {
        var subject = RiderIdentity.GetRiderId(http.User) ?? DriverIdentity.GetDriverId(http.User);
        if (string.IsNullOrWhiteSpace(subject))
        {
            error = Results.Json(new ErrorEnvelope(
                ErrorCodes.Unauthenticated,
                "Authentication is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status401Unauthorized);
            return null;
        }

        var hasRiderRole = RiderIdentity.IsInRiderRole(http.User);
        var hasDriverRole = DriverIdentity.IsInDriverRole(http.User);
        if (!hasRiderRole && !hasDriverRole)
        {
            error = Results.Json(new ErrorEnvelope(
                ErrorCodes.Forbidden,
                "The Rider or Driver role is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status403Forbidden);
            return null;
        }

        error = null;
        return new TripChatActor(subject, hasRiderRole, hasDriverRole);
    }

    private static IResult BadRequest(HttpContext http, string message) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.ValidationFailed,
            message,
            RetryDirectives.DoNotRetry,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status400BadRequest);

    private static IResult NotFound(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            "TRIP_NOT_FOUND",
            "No chat is available for this ride.",
            RetryDirectives.DoNotRetry,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status404NotFound);

    private static IResult Closed(HttpContext http, Guid tripId) =>
        Results.Json(new ErrorEnvelope(
            "CHAT_CLOSED",
            "Chat is available only while the ride is active.",
            RetryDirectives.RefreshResource,
            tripId,
            http.TraceIdentifier), statusCode: StatusCodes.Status409Conflict);

    private static IResult DuplicateKey(HttpContext http, Guid tripId) =>
        Results.Json(new ErrorEnvelope(
            "CHAT_DUPLICATE_KEY",
            "clientMessageId was already used for a different message body.",
            RetryDirectives.DoNotRetry,
            tripId,
            http.TraceIdentifier), statusCode: StatusCodes.Status409Conflict);

    private static IResult RateLimited(HttpContext http, Guid tripId)
    {        http.Response.Headers.RetryAfter = "60";
        return Results.Json(new ErrorEnvelope(
            "CHAT_RATE_LIMITED",
            "Too many messages; wait before retrying.",
            RetryDirectives.RefreshResource,
            tripId,
            http.TraceIdentifier), statusCode: StatusCodes.Status429TooManyRequests);
    }

    private static IResult Unavailable(HttpContext http, Guid tripId) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.InfrastructureError,
            "Chat is temporarily unavailable; retry the same operation.",
            RetryDirectives.RetrySameCommand,
            tripId,
            http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable);
}
