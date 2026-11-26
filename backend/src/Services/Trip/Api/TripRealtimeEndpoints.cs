using Microsoft.AspNetCore.Http.Features;
using Trip.Application;

namespace Trip.Api;

// Authenticated Server-Sent Events snapshot channel:
//
//   GET /rides/{tripId}/events          Rider role, owner only
//   GET /driver/rides/{tripId}/events   Driver role, current assignment only
//
// Auth/ownership failures happen before any response bytes: unauthenticated
// callers receive the stable 401 envelope, a foreign Rider/Driver receives the
// same 404 as the canonical snapshot endpoints (no existence leak), and the
// Driver policy rejects the wrong role with 403. The event payload is the
// existing TripSnapshotDto projection; no internal keys, PIN, or secrets are
// added. See docs/TRIP-REALTIME.md for the wire contract.
public static class TripRealtimeEndpoints
{
    public static void MapTripRealtimeEndpoints(this WebApplication app)
    {
        app.MapGet("/rides/{tripId:guid}/events", HandleRiderAsync)
            .RequireAuthorization("Rider");
        app.MapGet("/driver/rides/{tripId:guid}/events", HandleDriverAsync)
            .RequireAuthorization("Driver");
    }

    private static async Task HandleRiderAsync(
        HttpContext http,
        Guid tripId,
        ITripSnapshotStreamSource source,
        ITripStreamClock clock,
        TripSnapshotStreamOptions options,
        CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
        {
            await WriteErrorAsync(http, StatusCodes.Status401Unauthorized,
                ErrorCodes.Unauthenticated, "Authentication is required.",
                RetryDirectives.ReauthOrUserAction).ConfigureAwait(false);
            return;
        }

        if (!RiderIdentity.IsInRiderRole(http.User))
        {
            await WriteErrorAsync(http, StatusCodes.Status403Forbidden,
                ErrorCodes.Forbidden, "The Rider role is required.",
                RetryDirectives.ReauthOrUserAction).ConfigureAwait(false);
            return;
        }

        await StreamAsync(
            http,
            "The Trip does not exist for the Rider.",
            token => source.ReadForRiderAsync(tripId, riderId, token),
            clock,
            options,
            ct).ConfigureAwait(false);
    }

    private static async Task HandleDriverAsync(
        HttpContext http,
        Guid tripId,
        ITripSnapshotStreamSource source,
        ITripStreamClock clock,
        TripSnapshotStreamOptions options,
        CancellationToken ct)
    {
        if (!DriverIdentity.TryGetAuthenticatedDriverId(http.User, out var driverId))
        {
            await WriteErrorAsync(http, StatusCodes.Status401Unauthorized,
                ErrorCodes.Unauthenticated, "Authentication is required.",
                RetryDirectives.ReauthOrUserAction).ConfigureAwait(false);
            return;
        }

        if (!DriverIdentity.IsInDriverRole(http.User))
        {
            await WriteErrorAsync(http, StatusCodes.Status403Forbidden,
                ErrorCodes.Forbidden, "The Driver role is required.",
                RetryDirectives.ReauthOrUserAction).ConfigureAwait(false);
            return;
        }

        await StreamAsync(
            http,
            "The Trip does not exist for the Driver.",
            token => source.ReadForDriverAsync(tripId, driverId, token),
            clock,
            options,
            ct).ConfigureAwait(false);
    }

    private static async Task StreamAsync(
        HttpContext http,
        string notFoundMessage,
        Func<CancellationToken, Task<TripSnapshotDto?>> readSnapshot,
        ITripStreamClock clock,
        TripSnapshotStreamOptions options,
        CancellationToken ct)
    {
        // The first read doubles as the ownership proof: no response bytes or
        // event-stream headers are produced until this succeeds.
        var initial = await readSnapshot(ct).ConfigureAwait(false);
        if (initial is null)
        {
            await WriteErrorAsync(http, StatusCodes.Status404NotFound,
                ErrorCodes.ActiveTripNotFound, notFoundMessage,
                RetryDirectives.DoNotRetry).ConfigureAwait(false);
            return;
        }

        http.Response.StatusCode = StatusCodes.Status200OK;
        http.Response.ContentType = "text/event-stream";
        http.Response.Headers.CacheControl = "no-store";
        http.Response.Headers["X-Accel-Buffering"] = "no";
        http.Features.Get<IHttpResponseBodyFeature>()?.DisableBuffering();
        await http.Response.StartAsync(ct).ConfigureAwait(false);

        try
        {
            await TripSnapshotStream.RunAsync(
                http.Response.Body, initial, readSnapshot, clock, options, ct)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            // Client disconnected; the request scope is already unwinding.
        }
        catch (IOException)
        {
            // Peer closed the socket between writes.
        }
    }

    private static Task WriteErrorAsync(
        HttpContext http, int statusCode, string code, string message, string retryDirective)
    {
        http.Response.StatusCode = statusCode;
        return http.Response.WriteAsJsonAsync(
            new ErrorEnvelope(code, message, retryDirective, null, http.TraceIdentifier));
    }
}
