using Trip.Application;

namespace Trip.Api;

public static class TripReplacementEndpoints
{
    public static void MapTripReplacementEndpoints(this WebApplication app)
    {
        app.MapPost("/internal/trip/replacement-authority/check", CheckAsync)
            .RequireAuthorization("MatchingService");
    }

    private static async Task<IResult> CheckAsync(TripReplacementRequest request,
        TripReplacementAuthorityService authority, CancellationToken ct)
    {
        var decision = await authority.CheckAsync(request, ct);
        // A structurally invalid command is the caller's permanent contract
        // error; dependency unavailability is retryable, never a permission
        // denial. Only conclusive evidence produces a normal 200 denial.
        if (decision.Reason == "invalid-replacement-request")
            return Results.BadRequest(decision);
        return decision.Retryable
            ? Results.Json(decision, statusCode: StatusCodes.Status503ServiceUnavailable)
            : Results.Json(decision);
    }
}
