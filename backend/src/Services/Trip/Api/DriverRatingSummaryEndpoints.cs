using Microsoft.EntityFrameworkCore;
using RideHailing.Security;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Driver rating chip for the income tab:
//   GET /driver/rating-summary -> { average: number|null, count: number }
//
// Trip owns the rating rows. A row exists only for a Trip the Rider actually
// rated, and the rating write accepts only a COMPLETED Trip; the join below
// keeps that invariant explicit so a cancelled Trip can never contribute.
// The aggregate is one SQL GROUP BY over the authenticated Driver's own
// ratings; a driver with no ratings gets an honest null average, never a
// manufactured default score.
public static class DriverRatingSummaryEndpoints
{
    public static void MapDriverRatingSummaryEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/rating-summary", HandleAsync).RequireAuthorization("Driver");
    }

    public sealed record DriverRatingSummaryDto(double? Average, int Count);

    private static async Task<IResult> HandleAsync(
        HttpContext http, TripDbContext db, CancellationToken ct)
    {
        var driverId = RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId))
            return Unauthorized(http);

        try
        {
            // Count/Sum keep the projection portable and avoid a second query.
            // The rating's DriverId is the authoritative ownership column
            // (indexed with CreatedAt); the Trip join enforces the COMPLETED
            // half of the same fact, so cancelled/unrated Trips add nothing.
            var aggregate = await (
                from rating in db.Ratings.AsNoTracking()
                join trip in db.Trips.AsNoTracking() on rating.TripId equals trip.TripId
                where rating.DriverId == driverId
                    && trip.State == "COMPLETED"
                group rating by 1 into grouped
                select new
                {
                    Count = grouped.Count(),
                    Sum = grouped.Sum(x => x.Stars),
                })
                .SingleOrDefaultAsync(ct);

            var count = aggregate?.Count ?? 0;
            return Results.Ok(new DriverRatingSummaryDto(
                count == 0 ? null : (double)aggregate!.Sum / count,
                count));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static bool IsUnavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is Npgsql.NpgsqlException or DbUpdateException or InvalidOperationException or
         TimeoutException);

    private static IResult Unauthorized(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.Unauthenticated,
            "Authentication is required.",
            RetryDirectives.ReauthOrUserAction,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status401Unauthorized);

    private static IResult InfrastructureFailure(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.InfrastructureError,
            "The operation could not be completed.",
            RetryDirectives.RetrySameCommand,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status500InternalServerError);
}
