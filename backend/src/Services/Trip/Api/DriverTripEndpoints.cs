using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Messaging;
using RideHailing.Security;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

public static class DriverTripEndpoints
{
    public sealed record CommandBody(Guid OperationId, Guid ReservationId, int MatchingRound, long ExpectedVersion);

    public static void MapDriverTripEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/rides/active", (HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct) => ReadAsync(null, h, db, driver, ct)).RequireAuthorization("Driver");
        app.MapGet("/driver/rides/{tripId:guid}", (Guid tripId, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct) => ReadAsync(tripId, h, db, driver, ct)).RequireAuthorization("Driver");
        app.MapPost("/driver/rides/{tripId:guid}/start", (Guid tripId, CommandBody body, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct) => CommandAsync(tripId, body, h, db, driver, true, ct)).RequireAuthorization("Driver");
        app.MapPost("/driver/rides/{tripId:guid}/complete", (Guid tripId, CommandBody body, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct) => CommandAsync(tripId, body, h, db, driver, false, ct)).RequireAuthorization("Driver");
        app.MapPost("/internal/trip/driver-authority", AuthorityAsync).RequireAuthorization("DriverService");
    }

    private static async Task<IResult> ReadAsync(Guid? id, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        try
        {
            var session = await driver.AssignmentAsync(actor, ct);
            if (session is null || !RuntimeAuthentication.SessionMatches(h.User, session.SessionEpoch, session.SessionId))
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            var query = db.Trips.AsNoTracking().Where(x => x.AssignedDriverId == actor);
            query = id is { } tripId ? query.Where(x => x.TripId == tripId) :
                query.Where(x => x.State != "COMPLETED" && x.State != "CANCELLED" && x.State != "MATCH_FAILED");
            var row = await query.OrderByDescending(x => x.CreatedAt).FirstOrDefaultAsync(ct);
            return row is null ? Error(h, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry) : Results.Ok(await SnapshotAsync(db, row, ct));
        }
        catch (Exception ex) when (Unavailable(ex, ct)) { return Error(h, 503, "DEPENDENCY_UNAVAILABLE", RetryDirectives.RetrySameCommand); }
    }

    private static async Task<IResult> CommandAsync(Guid tripId, CommandBody body, HttpContext h, TripDbContext db,
        DriverAuthorityClient driver, bool start, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body.OperationId == Guid.Empty || body.ReservationId == Guid.Empty || body.ExpectedVersion < 1 || body.MatchingRound < 0)
            return Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry);
        try
        {
            // The synchronous authority query precedes the local transaction.
            var assignment = await driver.AssignmentAsync(actor, ct);
            if (assignment is null || !RuntimeAuthentication.SessionMatches(h.User, assignment.SessionEpoch, assignment.SessionId))
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({body.OperationId.ToString()}, 0))", ct);
            var row = (await db.Trips.FromSqlInterpolated($"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (row is null || row.AssignedDriverId != actor) return Error(h, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry);
            if (row.ReservationId != body.ReservationId || row.MatchingRound != body.MatchingRound)
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);
            var prior = await db.DriverOperations.FindAsync(["Complete", body.OperationId], ct);
            if (prior is not null)
            {
                if (start || prior.Kind != "Complete" || prior.TripId != tripId || prior.DriverId != actor ||
                    prior.ReservationId != body.ReservationId || prior.ExpectedTripVersion != body.ExpectedVersion)
                    return Error(h, 409, "IDEMPOTENCY_CONFLICT", RetryDirectives.DoNotRetry);
                h.Response.Headers["X-Operation-Outcome"] = "Replay";
                return Results.Ok(await SnapshotAsync(db, row, ct));
            }
            if (row.Version != body.ExpectedVersion) return Error(h, 409, "STALE_VERSION", RetryDirectives.RefreshResource);
            if (assignment.TripId != tripId || assignment.ReservationId != body.ReservationId || assignment.MatchingRound != body.MatchingRound)
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);
            var trip = TripMapper.ToDomain(row);
            if (start)
            {
                if (trip.State != TripState.ReadyToStart || !trip.IsPaymentAuthorized || assignment.Status != "RESERVED")
                    return Error(h, 409, "START_CONFLICT", RetryDirectives.RefreshResource);
                // Missing server-owned current challenge evidence fails closed.
                // No request field, test fixture or runtime option grants this precondition.
                return Error(h, 412, "PICKUP_VERIFICATION_REQUIRED", RetryDirectives.DoNotRetry);
            }
            if (trip.State != TripState.InProgress || assignment.Status != "ON_TRIP")
                return Error(h, 409, "COMPLETE_CONFLICT", RetryDirectives.RefreshResource);
            var existing = await db.DriverOperations.AnyAsync(x => x.TripId == tripId && x.Kind == "Complete" && x.ReservationId == body.ReservationId, ct);
            if (existing) return Error(h, 409, "IDEMPOTENCY_CONFLICT", RetryDirectives.ReconcileExisting);
            var now = DateTime.UtcNow;
            var command = new DriverRuntimeCommand(body.OperationId, tripId, actor, body.ReservationId,
                body.MatchingRound, assignment.Version, tripId.ToString("D"));
            db.DriverOperations.Add(new() { OperationId = body.OperationId, TripId = tripId, Kind = "Complete", DriverId = actor,
                ReservationId = body.ReservationId, ExpectedTripVersion = body.ExpectedVersion,
                CommandJson = JsonSerializer.Serialize(command), CreatedAt = now, NextAttemptAt = now });
            trip.CompleteTrip(actor, body.ReservationId, body.MatchingRound, now);
            // Repository stages Saga/capture and outbox inside this same transaction.
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            await h.RequestServices.GetRequiredService<TripDriverDispatch>().DispatchAsync(body.OperationId, ct);
            h.Response.Headers["X-Operation-Outcome"] = "Applied";
            return Results.Ok(await SnapshotAsync(db, row, ct));
        }
        catch (Exception ex) when (Unavailable(ex, ct)) { return Error(h, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId); }
    }

    private static async Task<IResult> AuthorityAsync(DriverTripAuthorityQuery query, TripDbContext db, CancellationToken ct)
    {
        // Production Start has no verified challenge authority. Completion must bind
        // byte-for-byte to the durable Trip-owned request and terminal assignment.
        if (query.Operation != "Complete") return Results.Ok(new DriverTripAuthorityResult(false));
        var c = query.Command;
        var op = await db.DriverOperations.AsNoTracking().SingleOrDefaultAsync(x => x.Kind == "Complete" && x.OperationId == c.OperationId, ct);
        var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == c.TripId, ct);
        return Results.Ok(new DriverTripAuthorityResult(op?.Kind == "Complete" && op.CommandJson == JsonSerializer.Serialize(c) &&
            row?.State == "COMPLETED" && row.AssignedDriverId == c.DriverId && row.ReservationId == c.ReservationId && row.MatchingRound == c.MatchingRound));
    }

    private static async Task<TripSnapshotDto> SnapshotAsync(TripDbContext db, TripRecord row, CancellationToken ct)
    {
        var saga = await db.Sagas.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == row.TripId, ct);
        var payment = saga is null ? "UNAVAILABLE" : saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" :
            row.State == "COMPLETED" ? saga.CaptureResolved ? "CAPTURED" : saga.CaptureKey is not null ? "CAPTURE_PENDING" : "UNAVAILABLE" :
            saga.AuthorizationResolved && saga.AuthorizationSucceeded && !saga.CancelRequested ? "AUTHORIZED" :
            saga.CurrentStep == "PAYMENT_AUTH_PENDING" ? "PENDING" : "UNAVAILABLE";
        var sync = await db.DriverOperations.AsNoTracking().Where(x => x.TripId == row.TripId && x.Kind == "Complete")
            .Select(x => x.Status).SingleOrDefaultAsync(ct);
        return TripSnapshotDto.FromDomain(TripMapper.ToDomain(row)) with { PaymentStatus = payment, DriverSynchronizationStatus = sync };
    }

    private static IResult Error(HttpContext h, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(code, code == "PICKUP_VERIFICATION_REQUIRED" ? "Pickup verification is required before starting." :
            "Refresh the authorized Trip or retry the same operation as directed.", retry, resourceId, h.TraceIdentifier), statusCode: status);

    private static bool Unavailable(Exception ex, CancellationToken ct) => !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or HttpRequestException or TaskCanceledException or JsonException or IOException or TimeoutException ||
         ex.InnerException is NpgsqlException);
}
