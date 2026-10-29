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
        return Results.Json(decision);
    }
}
