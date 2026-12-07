using Trip.Application;
using Trip.Application.Scheduling;
using Trip.Domain;

namespace Trip.Api;

// Rider-owned future ride intent. POST stores the request; the opt-in
// Scheduling worker creates the real Trip later with fresh server pricing.
// No Trip state is added or changed by this surface.
public static class ScheduledRideEndpoints
{
    public static void MapScheduledRideEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/scheduled", HandleCreateAsync).RequireAuthorization("Rider");
        app.MapGet("/rides/scheduled", HandleListAsync).RequireAuthorization("Rider");
        app.MapPost("/rides/scheduled/{scheduledRideId:guid}/cancel", HandleCancelAsync)
            .RequireAuthorization("Rider");
    }

    public sealed record CreateScheduledRideBody(
        GeoDto? Pickup,
        GeoDto? Dropoff,
        List<GeoDto?>? Stops = null,
        string? ServiceTier = null,
        string? PaymentMethod = null,
        string? PromoCode = null,
        DateTime? ScheduledAt = null);

    public sealed record ScheduledRideCreatedDto(
        Guid ScheduledRideId, DateTime ScheduledAt, string Status);

    public sealed record ScheduledRideDto(
        Guid ScheduledRideId,
        GeoDto Pickup,
        GeoDto Dropoff,
        IReadOnlyList<GeoDto> Stops,
        string ServiceTier,
        string PaymentMethod,
        string? PromoCode,
        DateTime ScheduledAt,
        string Status,
        Guid? TripId,
        int Attempts,
        string? LastError,
        DateTime CreatedAt)
    {
        public static ScheduledRideDto FromDomain(ScheduledRide ride) => new(
            ride.ScheduledRideId,
            new GeoDto(ride.Pickup.Latitude, ride.Pickup.Longitude),
            new GeoDto(ride.Dropoff.Latitude, ride.Dropoff.Longitude),
            ride.Stops.Select(stop => new GeoDto(stop.Latitude, stop.Longitude)).ToArray(),
            ride.ServiceTier,
            ride.PaymentMethod,
            ride.PromoCode,
            ride.ScheduledAt,
            ride.Status,
            ride.TripId,
            ride.Attempts,
            ride.LastError,
            ride.CreatedAt);
    }

    public sealed record ScheduledRideListDto(IReadOnlyList<ScheduledRideDto> Items);

    private static async Task<IResult> HandleCreateAsync(
        HttpContext http,
        CreateScheduledRideBody? body,
        ScheduledRideService service,
        CancellationToken ct)
    {
        if (!TryGetRider(http, out var riderId, out var denied))
        {
            return denied;
        }

        if (body?.Pickup is null || body.Dropoff is null)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed,
                "Pickup and dropoff are required.");
        }

        if (body.Stops is { Count: > TripStops.MaxStops })
        {
            return BadRequest(http, ErrorCodes.ValidationFailed,
                $"At most {TripStops.MaxStops} stops are allowed.");
        }

        IReadOnlyList<GeoPoint>? stops = null;
        if (body.Stops is { Count: > 0 })
        {
            if (body.Stops.Any(stop => stop is null))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    "Each stop requires a latitude/longitude point.");
            }

            try
            {
                stops = body.Stops
                    .Select(stop => new GeoPoint(stop!.Latitude, stop.Longitude))
                    .ToArray();
            }
            catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
            {
                return BadRequest(http, ErrorCodes.ValidationFailed, ex.Message);
            }
        }

        var key = http.Request.Headers[CreateRideEndpoints.IdempotencyKeyHeader].FirstOrDefault();
        var request = new ScheduledRideRequest(
            body.Pickup.Latitude,
            body.Pickup.Longitude,
            body.Dropoff.Latitude,
            body.Dropoff.Longitude,
            stops,
            body.ServiceTier,
            body.PaymentMethod,
            body.PromoCode,
            body.ScheduledAt);

        ScheduledRideCreateResult result;
        try
        {
            result = await service.CreateAsync(riderId, request, key, DateTime.UtcNow, ct)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            return InfrastructureFailure(http);
        }

        if (result.Ride is not { } ride)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed,
                result.ValidationMessage ?? "The request is invalid.");
        }

        var created = new ScheduledRideCreatedDto(
            ride.ScheduledRideId, ride.ScheduledAt, ride.Status);
        return result.Replayed
            ? Results.Ok(created)
            : Results.Created($"/rides/scheduled/{ride.ScheduledRideId}", created);
    }

    private static async Task<IResult> HandleListAsync(
        HttpContext http, ScheduledRideService service, CancellationToken ct)
    {
        if (!TryGetRider(http, out var riderId, out var denied))
        {
            return denied;
        }

        try
        {
            var rides = await service.ListAsync(riderId, ct).ConfigureAwait(false);
            return Results.Ok(new ScheduledRideListDto(
                rides.Select(ScheduledRideDto.FromDomain).ToArray()));
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleCancelAsync(
        HttpContext http,
        Guid scheduledRideId,
        ScheduledRideService service,
        CancellationToken ct)
    {
        if (!TryGetRider(http, out var riderId, out var denied))
        {
            return denied;
        }

        ScheduledRideCancelStatus status;
        try
        {
            status = await service.CancelAsync(
                    scheduledRideId, riderId, DateTime.UtcNow, ct)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            return InfrastructureFailure(http);
        }

        return status switch
        {
            ScheduledRideCancelStatus.Cancelled => Results.Ok(new
            {
                scheduledRideId,
                status = ScheduledRideStatus.Cancelled,
            }),
            ScheduledRideCancelStatus.NotFound => Results.NotFound(new ErrorEnvelope(
                ErrorCodes.ScheduledRideNotFound,
                "The scheduled ride does not exist for the Rider.",
                RetryDirectives.DoNotRetry,
                scheduledRideId,
                http.TraceIdentifier)),
            _ => Results.Conflict(new ErrorEnvelope(
                ErrorCodes.ScheduledRideConflict,
                "The scheduled ride was already dispatched or failed.",
                RetryDirectives.RefreshResource,
                scheduledRideId,
                http.TraceIdentifier)),
        };
    }

    private static bool TryGetRider(
        HttpContext http, out string riderId, out IResult denied)
    {
        denied = Results.Empty;
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out riderId))
        {
            denied = Results.Json(
                new ErrorEnvelope(
                    ErrorCodes.Unauthenticated,
                    "Authentication is required.",
                    RetryDirectives.ReauthOrUserAction,
                    null,
                    http.TraceIdentifier),
                statusCode: StatusCodes.Status401Unauthorized);
            return false;
        }

        if (!RiderIdentity.IsInRiderRole(http.User))
        {
            denied = Results.Json(
                new ErrorEnvelope(
                    ErrorCodes.Forbidden,
                    "The Rider role is required.",
                    RetryDirectives.ReauthOrUserAction,
                    null,
                    http.TraceIdentifier),
                statusCode: StatusCodes.Status403Forbidden);
            return false;
        }

        return true;
    }

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));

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
