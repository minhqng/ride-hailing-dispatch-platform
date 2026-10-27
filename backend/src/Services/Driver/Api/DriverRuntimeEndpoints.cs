using System.Globalization;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using RideHailing.Security;

namespace Driver.Api;

public static class DriverRuntimeEndpoints
{
    public sealed record AcceptanceBody(Guid OperationId, Guid ReservationId, int MatchingRound, int ExpectedVersion, string CorrelationId);

    public static void MapDriverRuntimeEndpoints(this WebApplication app)
    {
        app.MapPost("/driver/trips/{tripId:guid}/accept", AcceptAsync).RequireAuthorization("Driver");
        app.MapGet("/internal/driver/{driverId}/assignment", AssignmentAsync).RequireAuthorization("TripService");
        app.MapPost("/internal/driver/trips/start", (DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct) => LifecycleAsync(c, services, true, ct))
            .RequireAuthorization("TripService");
        app.MapPost("/internal/driver/trips/complete", (DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct) => LifecycleAsync(c, services, false, ct))
            .RequireAuthorization("TripService");
        app.MapPost("/internal/driver/reservations/release", ReleaseAsync).RequireAuthorization("TripService");
    }

    private static async Task<IResult> AcceptAsync(Guid tripId, AcceptanceBody body, HttpContext http, IServiceProvider services, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(http.User);
        if (actor is null || !long.TryParse(http.User.FindFirst("driver_session_epoch")?.Value,
                NumberStyles.None, CultureInfo.InvariantCulture, out var epoch) ||
            string.IsNullOrWhiteSpace(http.User.FindFirst("driver_session_id")?.Value)) return Result("Unauthorized");
        var accept = services.GetService<AcceptDriverTripService>();
        if (accept is null) return Result("DependencyUnavailable");
        var outcome = await accept.AcceptAsync(new(body.OperationId, tripId, actor, body.ReservationId,
            body.MatchingRound, body.ExpectedVersion, body.CorrelationId), epoch, http.User.FindFirst("driver_session_id")!.Value, ct);
        return Result(outcome.Outcome, outcome.Version);
    }

    private static async Task<IResult> AssignmentAsync(string driverId, IServiceProvider services, CancellationToken ct)
    {
        var db = services.GetService<DriverDbContext>();
        if (db is null) return Result("DependencyUnavailable");
        var row = await db.Drivers.AsNoTracking().SingleOrDefaultAsync(x => x.DriverId == driverId, ct);
        if (row is null) return Result("NotFound");
        var round = row.ReservationId is { } reservation ?
            (await db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.ReservationId == reservation, ct))?.MatchingRound : null;
        return Results.Ok(new DriverAssignmentState(row.DriverId, row.Status, row.Version, row.ReservedTripId,
            row.ReservationId, round, row.SessionEpoch, row.LifecycleSessionId));
    }

    private static async Task<IResult> LifecycleAsync(DriverRuntimeCommand c, IServiceProvider services, bool start, CancellationToken ct)
    {
        if (!AcceptDriverTripService.Valid(c)) return Result("ValidationFailure");
        if (services.GetService<MarkTripStartedService>() is not { } starter ||
            services.GetService<MarkTripCompletedService>() is not { } completer) return Result("DependencyUnavailable");
        var request = new DriverTripLifecycleRequest(c.DriverId, c.TripId, c.ReservationId, c.MatchingRound,
            c.ExpectedVersion, "trip", c.OperationId, new(c.MatchingRound, c.CorrelationId, c.OperationId.ToString("D")));
        var result = start ? await starter.StartAsync(request, ct) : await completer.CompleteAsync(request, ct);
        return result switch
        {
            DriverTripLifecycleOutcome.Applied a => Result("Applied", a.Version),
            DriverTripLifecycleOutcome.Replay r => Result("Replay", r.Version),
            DriverTripLifecycleOutcome.ValidationFailure => Result("ValidationFailure"),
            DriverTripLifecycleOutcome.Conflict => Result("Conflict"),
            DriverTripLifecycleOutcome.AuthorityDenied => Result("PreconditionFailed"),
            DriverTripLifecycleOutcome.DependencyUnavailable => Result("UnknownOutcome"),
            _ => Result("DependencyUnavailable")
        };
    }

    private static async Task<IResult> ReleaseAsync(DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct)
    {
        if (!AcceptDriverTripService.Valid(c)) return Result("ValidationFailure");
        var release = services.GetService<ReleaseDriverService>();
        if (release is null) return Result("DependencyUnavailable");
        var result = await release.ReleaseAsync(new(c.DriverId, c.TripId, c.ReservationId, "cancelled")
        { RuntimeCommand = c, Lineage = new(c.MatchingRound, c.CorrelationId, c.OperationId.ToString("D")) }, ct);
        return result switch
        {
            ReleaseDriverOutcome.Released a => Result("Applied", a.Version),
            ReleaseDriverOutcome.ReplayAlreadyReleased r => Result("Replay", r.Version),
            ReleaseDriverOutcome.NotFound => Result("NotFound"),
            ReleaseDriverOutcome.ValidationFailure => Result("ValidationFailure"),
            ReleaseDriverOutcome.StaleReservationConflict or ReleaseDriverOutcome.NotApplicable => Result("Conflict"),
            _ => Result("UnknownOutcome")
        };
    }

    private static IResult Result(string outcome, int? version = null) => Results.Json(new DriverRuntimeResult(outcome, version), statusCode: outcome switch
    {
        "Applied" or "Replay" => 200, "ValidationFailure" => 400, "Unauthorized" => 403,
        "NotFound" => 404, "Conflict" => 409, "PreconditionFailed" => 412, _ => 503
    });
}
