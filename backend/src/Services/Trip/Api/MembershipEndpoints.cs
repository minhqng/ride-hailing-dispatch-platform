using Trip.Application;

namespace Trip.Api;

// Rider-owned membership projection. The authenticated subject is the only
// identity input; there is no riderId parameter and no tier in the request.
public static class MembershipEndpoints
{
    public static void MapMembershipEndpoints(this WebApplication app)
    {
        app.MapGet("/membership/me", HandleMeAsync).RequireAuthorization("Rider");
    }

    public sealed record MembershipBenefitsDto(
        int DiscountPercent, int DiscountBps, long MaxDiscountMinor);

    public sealed record MembershipStatsDto(
        DateTime From,
        DateTime To,
        int WindowDays,
        int CompletedTrips,
        long SpendMinor);

    public sealed record MembershipProgressDto(
        string NextTier,
        int TripsRequired,
        long SpendRequiredMinor,
        int TripsRemaining,
        long SpendRemainingMinor,
        double TripsProgressPercent,
        double SpendProgressPercent,
        double OverallProgressPercent);

    public sealed record MembershipDto(
        string RiderId,
        string Tier,
        bool IsOverride,
        MembershipBenefitsDto Benefits,
        MembershipStatsDto Stats,
        string? NextTier,
        MembershipProgressDto? Progress,
        DateTime UpdatedAt);

    private static async Task<IResult> HandleMeAsync(
        HttpContext http, MembershipService membership, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        if (!RiderIdentity.IsInRiderRole(http.User))
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");

        try
        {
            var snapshot = await membership.GetAsync(riderId, DateTime.UtcNow, ct)
                .ConfigureAwait(false);
            var progress = snapshot.Progress is { } p
                ? new MembershipProgressDto(
                    p.NextTier, p.TripsRequired, p.SpendRequiredMinor,
                    p.TripsRemaining, p.SpendRemainingMinor,
                    p.TripsProgressPercent, p.SpendProgressPercent, p.OverallProgressPercent)
                : null;

            return Results.Ok(new MembershipDto(
                snapshot.RiderId,
                snapshot.Benefit.Tier,
                snapshot.IsOverride,
                new MembershipBenefitsDto(
                    snapshot.Benefit.DiscountPercent,
                    snapshot.Benefit.DiscountBps,
                    snapshot.Benefit.MaxDiscountMinor),
                new MembershipStatsDto(
                    snapshot.Stats.From,
                    snapshot.Stats.To,
                    snapshot.Stats.WindowDays,
                    snapshot.Stats.CompletedTrips,
                    snapshot.Stats.SpendMinor),
                snapshot.NextTier,
                progress,
                snapshot.UpdatedAt));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return Results.Json(new ErrorEnvelope(
                ErrorCodes.InfrastructureError,
                "Membership is temporarily unavailable.",
                RetryDirectives.RetrySameCommand,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable);
        }
    }

    private static bool IsUnavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is Npgsql.NpgsqlException or Microsoft.EntityFrameworkCore.DbUpdateException or
         InvalidOperationException or TimeoutException);

    private static IResult Unauthorized(HttpContext http, string code, string message) =>
        Results.Json(new ErrorEnvelope(
            code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status401Unauthorized);

    private static IResult Forbidden(HttpContext http, string code, string message) =>
        Results.Json(new ErrorEnvelope(
            code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status403Forbidden);
}
