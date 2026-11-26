using Matching.Application;

namespace Matching.Api;

/// <summary>
/// Privacy-limited Rider read edge (docs/MATCHING-REALTIME.md). Advisory only:
/// it never assigns a driver or proves availability. The response carries no
/// driver identity, plate, reservation id, or raw coordinate.
/// </summary>
public static class NearbyDriversEndpoint
{
    public static void MapNearbyDrivers(this WebApplication app)
    {
        app.MapGet("/nearby-drivers", async Task<IResult> (
            string? lat,
            string? lon,
            string? radiusMeters,
            string? maxResults,
            INearbyDriverSource source,
            TimeProvider clock,
            HttpContext http,
            CancellationToken ct) =>
        {
            http.Response.Headers.CacheControl = "no-store";
            http.Response.Headers["X-Projection"] = NearbyDriversPolicy.ProjectionVersion;

            if (!NearbyDriversPolicy.TryCreate(lat, lon, radiusMeters, maxResults, out var query, out var error))
            {
                return Results.Json(
                    new NearbyError("INVALID_NEARBY_QUERY", error, "DO_NOT_RETRY", http.TraceIdentifier),
                    statusCode: StatusCodes.Status400BadRequest);
            }

            var now = clock.GetUtcNow().UtcDateTime;
            var result = await source.FindAsync(query, now, ct);
            if (result is NearbyDiscoveryResult.DependencyUnavailable)
            {
                return Results.Json(
                    new NearbyError(
                        "DEPENDENCY_UNAVAILABLE",
                        "Nearby driver projection is unavailable.",
                        "RETRY_WITH_BACKOFF",
                        http.TraceIdentifier),
                    statusCode: StatusCodes.Status503ServiceUnavailable);
            }

            var found = (NearbyDiscoveryResult.Found)result;
            return Results.Ok(NearbyDriversProjection.Project(found.Drivers, query, now, found.Truncated));
        })
        .RequireAuthorization("Rider")
        .WithName("NearbyDrivers");
    }
}

public sealed record NearbyError(
    string Code,
    string Message,
    string RetryDirective,
    string CorrelationId);
