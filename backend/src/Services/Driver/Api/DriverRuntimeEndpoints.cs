using RideHailing.Observability;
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

    public sealed record OperationsQueryBody(IReadOnlyList<Guid> OperationIds);

    public sealed record DriverOperationsQueryReply(IReadOnlyList<DriverOperationQueryItem> Results);

    public sealed record DriverReservationEvidenceReply(string Kind, string? DriverId, Guid TripId,
        Guid ReservationId, int? Version = null, DateTime? ReleasedAt = null, DateTime? CompletedAt = null,
        string? Status = null, Guid? CurrentReservationId = null, Guid? CurrentTripId = null,
        string? Reason = null);

    public sealed record DriverReserveReply(string Outcome, string? DriverId = null, Guid? TripId = null,
        Guid? ReservationId = null, int? ExpectedVersion = null, int? Version = null, string? Reason = null);

    public static void MapDriverRuntimeEndpoints(this WebApplication app)
    {
        app.MapPost("/driver/trips/{tripId:guid}/accept", AcceptAsync).RequireAuthorization("Driver");
        app.MapPost("/driver/runtime-operations/query", QueryOperationsAsync).RequireAuthorization("Driver");
        app.MapGet("/internal/driver/{driverId}/assignment", AssignmentAsync).RequireAuthorization("TripService");
        app.MapGet("/internal/driver/reservations/{reservationId:guid}", ReservationEvidenceAsync)
            .RequireAuthorization("ReservationEvidenceReader");
        app.MapPost("/internal/driver/trips/start", (DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct) => LifecycleAsync(c, services, true, ct))
            .RequireAuthorization("TripService");
        app.MapPost("/internal/driver/trips/complete", (DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct) => LifecycleAsync(c, services, false, ct))
            .RequireAuthorization("TripService");
        app.MapPost("/internal/driver/reservations/release", ReleaseAsync).RequireAuthorization("TripService");
        // Matching-owned reservation attempt ingress. The caller is an
        // authenticated Matching service; identities come from its durable
        // attempt ledger, never from a Rider/Driver client.
        app.MapPost("/internal/driver/reservations/reserve", ReserveAsync).RequireAuthorization("MatchingService");
    }

    private static async Task<IResult> ReserveAsync(DriverRuntimeCommand body, IServiceProvider services, CancellationToken ct)
    {
        if (!AcceptDriverTripService.Valid(body)) return Result("ValidationFailure");
        var reserve = services.GetService<ReserveDriverService>();
        if (reserve is null) return Result("DependencyUnavailable");
        var result = await reserve.ReserveAsync(new(body.DriverId, body.TripId, body.ReservationId,
            body.ExpectedVersion, new Driver.Messaging.DriverEventLineage(body.MatchingRound,
                body.CorrelationId, body.OperationId.ToString("D"))), ct);
        return result switch
        {
            ReserveDriverOutcome.Reserved r => Results.Ok(new DriverReserveReply("Reserved",
                r.DriverId, r.TripId, r.ReservationId, Version: r.Version)),
            ReserveDriverOutcome.ReplaySuccess r => Results.Ok(new DriverReserveReply("ReplaySuccess",
                r.DriverId, r.TripId, r.ReservationId, Version: r.Version)),
            ReserveDriverOutcome.DefinitivelyRejected r => Results.Ok(new DriverReserveReply("DefinitivelyRejected",
                r.DriverId, r.TripId, r.ReservationId, r.ExpectedVersion, Reason: r.Reason)),
            ReserveDriverOutcome.DifferentReservationConflict r => Results.Ok(new DriverReserveReply(
                "DifferentReservationConflict", Reason: r.Reason)),
            ReserveDriverOutcome.VersionConflict r => Results.Ok(new DriverReserveReply(
                "VersionConflict", Version: r.CurrentVersion)),
            ReserveDriverOutcome.NotAvailable r => Results.Ok(new DriverReserveReply(
                "NotAvailable", Reason: r.Reason)),
            ReserveDriverOutcome.NotFound => Results.NotFound(new DriverReserveReply("NotFound")),
            ReserveDriverOutcome.ValidationFailure r => Results.BadRequest(new DriverReserveReply(
                "ValidationFailure", Reason: r.Reason)),
            ReserveDriverOutcome.DependencyUnavailable r => Results.Json(new DriverReserveReply(
                "DependencyUnavailable", Reason: r.Reason), statusCode: StatusCodes.Status503ServiceUnavailable),
            _ => Results.Json(new DriverReserveReply("DependencyUnavailable", Reason: "unmapped-reserve-outcome"),
                statusCode: StatusCodes.Status503ServiceUnavailable)
        };
    }

    private static async Task<IResult> AcceptAsync(Guid tripId, AcceptanceBody body, HttpContext http, IServiceProvider services, CancellationToken ct)
    {
        using var activity = SafeTelemetry.Start(() => DriverTelemetry.Source.StartActivity("driver.accept"));
        activity?.SetTag("tripId", tripId);
        activity?.SetTag("reservationId", body.ReservationId);
        activity?.SetTag("matchingRound", body.MatchingRound);
        activity?.SetTag("expectedVersion", body.ExpectedVersion);
        var actor = RuntimeAuthentication.Subject(http.User);
        if (actor is null || !long.TryParse(http.User.FindFirst("driver_session_epoch")?.Value,
                NumberStyles.None, CultureInfo.InvariantCulture, out var epoch) ||
            string.IsNullOrWhiteSpace(http.User.FindFirst("driver_session_id")?.Value)) return Result("Unauthorized");
        activity?.SetTag("driverId", actor);
        var accept = services.GetService<AcceptDriverTripService>();
        if (accept is null) return Result("DependencyUnavailable");
        var outcome = await accept.AcceptAsync(new(body.OperationId, tripId, actor, body.ReservationId,
            body.MatchingRound, body.ExpectedVersion, body.CorrelationId), epoch, http.User.FindFirst("driver_session_id")!.Value, ct);
        activity?.SetTag("acceptResult", outcome.Outcome);
        activity?.SetTag("resultingVersion", outcome.Version);
        return Result(outcome.Outcome, outcome.Version);
    }

    private static async Task<IResult> QueryOperationsAsync(OperationsQueryBody? body, HttpContext http,
        IServiceProvider services, CancellationToken ct)
    {
        var driverId = RideHailing.Security.RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId)) return Result("Unauthorized");
        if (body?.OperationIds is null)
            return Results.BadRequest(new { outcome = "ValidationFailure", reason = "operationIds is required" });
        var query = services.GetService<QueryDriverOperationsService>();
        if (query is null)
            return Results.Json(new { outcome = "DependencyUnavailable" },
                statusCode: StatusCodes.Status503ServiceUnavailable);
        var outcome = await query.QueryAsync(new(body.OperationIds, driverId), ct);
        return outcome switch
        {
            QueryDriverOperationsOutcome.Queried queried =>
                Results.Ok(new DriverOperationsQueryReply(queried.Results)),
            QueryDriverOperationsOutcome.ValidationFailure invalid =>
                Results.BadRequest(new { outcome = "ValidationFailure", reason = invalid.Reason }),
            QueryDriverOperationsOutcome.DependencyUnavailable unavailable =>
                Results.Json(new { outcome = "DependencyUnavailable", reason = unavailable.Reason },
                    statusCode: StatusCodes.Status503ServiceUnavailable),
            _ => Results.Json(new { outcome = "DependencyUnavailable" },
                statusCode: StatusCodes.Status503ServiceUnavailable)
        };
    }

    private static async Task<IResult> AssignmentAsync(string driverId, IServiceProvider services, CancellationToken ct)
    {
        var db = services.GetService<DriverDbContext>();
        if (db is null) return Result("DependencyUnavailable");
        var row = await db.Drivers.AsNoTracking().SingleOrDefaultAsync(x => x.DriverId == driverId, ct);
        if (row is null) return Result("NotFound");
        var history = row.ReservationId is { } reservation ?
            await db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.ReservationId == reservation, ct) : null;
        return Results.Ok(new DriverAssignmentState(row.DriverId, row.Status, row.Version, row.ReservedTripId,
            row.ReservationId, history?.MatchingRound, row.SessionEpoch, row.LifecycleSessionId,
            history?.ReservedAt));
    }

    private static async Task<IResult> LifecycleAsync(DriverRuntimeCommand c, IServiceProvider services, bool start, CancellationToken ct)
    {
        using var activity = SafeTelemetry.Start(() => DriverTelemetry.Source.StartActivity("driver.lifecycle." + (start ? "start" : "complete")));
        activity?.SetTag("driverId", c.DriverId);
        activity?.SetTag("tripId", c.TripId);
        activity?.SetTag("reservationId", c.ReservationId);
        activity?.SetTag("matchingRound", c.MatchingRound);
        activity?.SetTag("expectedVersion", c.ExpectedVersion);
        if (!AcceptDriverTripService.Valid(c)) return Result("ValidationFailure");
        if (services.GetService<MarkTripStartedService>() is not { } starter ||
            services.GetService<MarkTripCompletedService>() is not { } completer) return Result("DependencyUnavailable");
        var request = new DriverTripLifecycleRequest(c.DriverId, c.TripId, c.ReservationId, c.MatchingRound,
            c.ExpectedVersion, "trip", c.OperationId, new(c.MatchingRound, c.CorrelationId, c.OperationId.ToString("D")));
        var result = start ? await starter.StartAsync(request, ct) : await completer.CompleteAsync(request, ct);
        var response = result switch
        {
            DriverTripLifecycleOutcome.Applied a => Result("Applied", a.Version),
            DriverTripLifecycleOutcome.Replay r => Result("Replay", r.Version),
            DriverTripLifecycleOutcome.ValidationFailure => Result("ValidationFailure"),
            DriverTripLifecycleOutcome.Conflict => Result("Conflict"),
            DriverTripLifecycleOutcome.AuthorityDenied => Result("PreconditionFailed"),
            DriverTripLifecycleOutcome.DependencyUnavailable => Result("UnknownOutcome"),
            _ => Result("DependencyUnavailable")
        };
        activity?.SetTag("lifecycleResult", result switch
        {
            DriverTripLifecycleOutcome.Applied => "applied",
            DriverTripLifecycleOutcome.Replay => "replay",
            DriverTripLifecycleOutcome.ValidationFailure => "validation-failure",
            DriverTripLifecycleOutcome.Conflict => "conflict",
            DriverTripLifecycleOutcome.AuthorityDenied => "precondition-failed",
            DriverTripLifecycleOutcome.DependencyUnavailable => "unknown",
            _ => "dependency-unavailable"
        });
        if (result is DriverTripLifecycleOutcome.Applied applied) activity?.SetTag("resultingVersion", applied.Version);
        if (result is DriverTripLifecycleOutcome.Replay replay) activity?.SetTag("resultingVersion", replay.Version);
        return response;
    }

    /// <summary>
    /// Read-only exact reservation evidence for Trip/Matching replacement
    /// authority. It never mutates Driver state and never mints an identity.
    /// </summary>
    private static async Task<IResult> ReservationEvidenceAsync(Guid reservationId, string? driverId,
        Guid? tripId, IServiceProvider services, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(driverId) || driverId.Length > 128 ||
            tripId is null || tripId == Guid.Empty || reservationId == Guid.Empty)
            return Results.Json(new DriverReservationEvidenceReply("ValidationFailure", driverId,
                tripId ?? Guid.Empty, reservationId, Reason: "invalid-identity"), statusCode: 400);
        var query = services.GetService<QueryReservationOutcomeService>();
        if (query is null)
            return Results.Json(new DriverReservationEvidenceReply("DependencyUnavailable", driverId,
                tripId.Value, reservationId, Reason: "driver-db-not-configured"), statusCode: 503);

        var outcome = await query.QueryAsync(new(driverId, tripId.Value, reservationId), ct);
        return outcome switch
        {
            QueryReservationOutcome.DefinitivelyRejected x => Results.Json(
                new DriverReservationEvidenceReply("DefinitivelyRejected", x.DriverId, x.TripId,
                    x.ReservationId, x.ExpectedVersion, Reason: x.Reason)),
            QueryReservationOutcome.CurrentlyOwned x => Results.Json(
                new DriverReservationEvidenceReply("CurrentlyOwned", x.DriverId, x.TripId,
                    x.ReservationId, x.Version)),
            QueryReservationOutcome.HistoricallyReleased x => Results.Json(
                new DriverReservationEvidenceReply("HistoricallyReleased", x.DriverId, x.TripId,
                    x.ReservationId, ReleasedAt: x.ReleasedAt)),
            QueryReservationOutcome.HistoricallyCompleted x => Results.Json(
                new DriverReservationEvidenceReply("HistoricallyCompleted", x.DriverId, x.TripId,
                    x.ReservationId, CompletedAt: x.CompletedAt)),
            QueryReservationOutcome.CurrentlyOwnedByOther x => Results.Json(
                new DriverReservationEvidenceReply("CurrentlyOwnedByOther", x.DriverId, tripId.Value,
                    reservationId, Status: x.Status, CurrentReservationId: x.CurrentReservationId,
                    CurrentTripId: x.CurrentTripId)),
            QueryReservationOutcome.NotObserved x => Results.Json(
                new DriverReservationEvidenceReply("NotObserved", x.DriverId, x.TripId, x.ReservationId)),
            QueryReservationOutcome.ContradictoryIdentity x => Results.Json(
                new DriverReservationEvidenceReply("ContradictoryIdentity", driverId, tripId.Value,
                    reservationId, Reason: x.Reason)),
            QueryReservationOutcome.ValidationFailure x => Results.Json(
                new DriverReservationEvidenceReply("ValidationFailure", driverId, tripId.Value,
                    reservationId, Reason: x.Reason), statusCode: 400),
            QueryReservationOutcome.DependencyUnavailable x => Results.Json(
                new DriverReservationEvidenceReply("DependencyUnavailable", driverId, tripId.Value,
                    reservationId, Reason: x.Reason), statusCode: 503),
            _ => Results.Json(new DriverReservationEvidenceReply("DependencyUnavailable", driverId,
                tripId.Value, reservationId, Reason: "unknown-outcome"), statusCode: 503),
        };
    }

    private static async Task<IResult> ReleaseAsync(DriverRuntimeCommand c, IServiceProvider services, CancellationToken ct)
    {
        if (!AcceptDriverTripService.Valid(c)) return Result("ValidationFailure");
        var release = services.GetService<ReleaseDriverService>();
        if (release is null) return Result("DependencyUnavailable");
        var reason = c.ReleaseReason is "rejected" or "expired" ? c.ReleaseReason : "cancelled";
        var result = await release.ReleaseAsync(new(c.DriverId, c.TripId, c.ReservationId, reason)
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
