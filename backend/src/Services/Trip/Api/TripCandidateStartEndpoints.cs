using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;

namespace Trip.Api;

public static class TripCandidateStartEndpoints
{
    public static void MapTripCandidateStartEndpoints(this WebApplication app)
    {
        app.MapPost("/internal/trip/candidate-start/check", CheckAsync)
            .RequireAuthorization("MatchingService");
    }

    private static async Task<IResult> CheckAsync(TripCandidateStartRequest request,
        TripCandidateStartAuthorityService authority, CancellationToken ct)
    {
        try
        {
            var decision = await authority.CheckAsync(request, ct);
            return decision.Reason == "invalid-candidate-start-request"
                ? Results.BadRequest(decision)
                : Results.Json(decision);
        }
        catch (Exception ex) when (IsDependencyFailure(ex, ct))
        {
            return Results.Json(new TripCandidateStartDecision(false,
                "candidate-start-authority-unavailable", Retryable: true,
                TripId: request.TripId, MatchingRound: request.MatchingRound),
                statusCode: StatusCodes.Status503ServiceUnavailable);
        }
    }

    private static bool IsDependencyFailure(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or TimeoutException or IOException ||
         ex.InnerException is NpgsqlException);
}
