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
        app.MapPost("/driver/rides/{tripId:guid}/arrived", (Guid tripId, CommandBody body, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct) => ArrivedAsync(tripId, body, h, db, driver, ct)).RequireAuthorization("Driver");
        app.MapPost("/driver/rides/{tripId:guid}/start", (Guid tripId, CommandBody body, HttpContext h, TripDbContext db, DriverAuthorityClient driver, PickupChallengeService pickup, MembershipService membership, CancellationToken ct) => CommandAsync(tripId, body, h, db, driver, pickup, membership, true, ct)).RequireAuthorization("Driver");
        app.MapPost("/driver/rides/{tripId:guid}/complete", (Guid tripId, CommandBody body, HttpContext h, TripDbContext db, DriverAuthorityClient driver, PickupChallengeService pickup, MembershipService membership, CancellationToken ct) => CommandAsync(tripId, body, h, db, driver, pickup, membership, false, ct)).RequireAuthorization("Driver");
        app.MapPost("/internal/trip/driver-authority", AuthorityAsync).RequireAuthorization("DriverService");
    }

    private static async Task<IResult> ReadAsync(Guid? id, HttpContext h, TripDbContext db, DriverAuthorityClient driver, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        try
        {
            var session = await driver.AssignmentAsync(actor, ct);
            var sessionMatches = session is not null &&
                RuntimeAuthentication.SessionMatches(h, session.SessionEpoch, session.SessionId);
            var query = db.Trips.AsNoTracking().Where(x => x.AssignedDriverId == actor);
            query = id is { } tripId ? query.Where(x => x.TripId == tripId) :
                query.Where(x => x.State != "COMPLETED" && x.State != "CANCELLED" && x.State != "MATCH_FAILED");
            var row = await query.OrderByDescending(x => x.CreatedAt).FirstOrDefaultAsync(ct);
            // Read-only projection: an authenticated approved Driver may view a trip
            // currently assigned to that same driver even when a different device
            // session owns the assignment (e.g. demo bot). Mutations stay fenced by
            // the session check below.
            if (!sessionMatches && row is null)
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            return row is null ? Error(h, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry) : Results.Ok(await SnapshotAsync(db, row, ct));
        }
        catch (Exception ex) when (Unavailable(ex, ct)) { return Error(h, 503, "DEPENDENCY_UNAVAILABLE", RetryDirectives.RetrySameCommand); }
    }

    private static async Task<IResult> CommandAsync(Guid tripId, CommandBody body, HttpContext h, TripDbContext db,
        DriverAuthorityClient driver, PickupChallengeService pickup, MembershipService membership,
        bool start, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body.OperationId == Guid.Empty || body.ReservationId == Guid.Empty || body.ExpectedVersion < 1 || body.MatchingRound < 0)
            return Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry);
        try
        {
            // The synchronous authority query precedes the local transaction.
            var assignment = await driver.AssignmentAsync(actor, ct);
            if (assignment is null || !RuntimeAuthentication.SessionMatches(h, assignment.SessionEpoch, assignment.SessionId))
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({body.OperationId.ToString()}, 0))", ct);
            var row = (await db.Trips.FromSqlInterpolated($"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (row is null || row.AssignedDriverId != actor) return Error(h, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry);
            if (row.ReservationId != body.ReservationId || row.MatchingRound != body.MatchingRound)
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);
            var kind = start ? "Start" : "Complete";
            var prior = await db.DriverOperations.FindAsync([kind, body.OperationId], ct);
            if (prior is not null)
            {
                if (prior.TripId != tripId || prior.DriverId != actor ||
                    prior.ReservationId != body.ReservationId || prior.ExpectedTripVersion != body.ExpectedVersion)
                    return Error(h, 409, "IDEMPOTENCY_CONFLICT", RetryDirectives.DoNotRetry);
                h.Response.Headers["X-Operation-Outcome"] = "Replay";
                return Results.Ok(await SnapshotAsync(db, row, ct));
            }
            if (row.Version != body.ExpectedVersion) return Error(h, 409, "STALE_VERSION", RetryDirectives.RefreshResource);
            if (assignment.TripId != tripId || assignment.ReservationId != body.ReservationId || assignment.MatchingRound != body.MatchingRound)
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);
            var trip = TripMapper.ToDomain(row);
            var now = DateTime.UtcNow;
            if (start)
            {
                // Canonical Start guard (docs/06 §7.3 #3): the domain accepts
                // READY_TO_START or a payment-authorized DRIVER_ARRIVED (the
                // authorize-before-arrival ordering), so the endpoint guard
                // must accept both. Payment authorization, assignment and
                // terminal-state rejection are re-enforced inside StartTrip.
                if (trip.State is not (TripState.ReadyToStart or TripState.DriverArrived) ||
                    !trip.IsPaymentAuthorized || assignment.Status != "RESERVED")
                    return Error(h, 409, "START_CONFLICT", RetryDirectives.RefreshResource);
                // W12 server guard: the current challenge must be VERIFIED and
                // still bound to this exact assignment. No request field or
                // client claim can substitute for the durable row.
                if (!await pickup.IsCurrentVerifiedAsync(row, now, ct))
                    return Error(h, 412, "PICKUP_VERIFICATION_REQUIRED", RetryDirectives.DoNotRetry);
                var startCommand = new DriverRuntimeCommand(body.OperationId, tripId, actor, body.ReservationId,
                    body.MatchingRound, assignment.Version, tripId.ToString("D"));
                db.DriverOperations.Add(new() { OperationId = body.OperationId, TripId = tripId, Kind = "Start", DriverId = actor,
                    ReservationId = body.ReservationId, ExpectedTripVersion = body.ExpectedVersion,
                    CommandJson = JsonSerializer.Serialize(startCommand), CreatedAt = now, NextAttemptAt = now });
                trip.StartTrip(actor, body.ReservationId, body.MatchingRound, now);
                await new TripRepository(db).SaveAsync(trip, ct);
                await tx.CommitAsync(ct);
                // The durable Start operation is executed outside the Trip
                // transaction. Its authority is granted only for an exact
                // Start command on an IN_PROGRESS row, and the recovery pump
                // retries it if the Driver call is unknown.
                await h.RequestServices.GetRequiredService<TripDriverDispatch>().DispatchAsync(body.OperationId, ct, "Start");
                h.Response.Headers["X-Operation-Outcome"] = "Applied";
                return Results.Ok(await SnapshotAsync(db, row, ct));
            }
            if (trip.State != TripState.InProgress || assignment.Status != "ON_TRIP")
                return Error(h, 409, "COMPLETE_CONFLICT", RetryDirectives.RefreshResource);
            var existing = await db.DriverOperations.AnyAsync(x => x.TripId == tripId && x.Kind == "Complete" && x.ReservationId == body.ReservationId, ct);
            if (existing) return Error(h, 409, "IDEMPOTENCY_CONFLICT", RetryDirectives.ReconcileExisting);
            var command = new DriverRuntimeCommand(body.OperationId, tripId, actor, body.ReservationId,
                body.MatchingRound, assignment.Version, tripId.ToString("D"));
            db.DriverOperations.Add(new() { OperationId = body.OperationId, TripId = tripId, Kind = "Complete", DriverId = actor,
                ReservationId = body.ReservationId, ExpectedTripVersion = body.ExpectedVersion,
                CommandJson = JsonSerializer.Serialize(command), CreatedAt = now, NextAttemptAt = now });
            trip.CompleteTrip(actor, body.ReservationId, body.MatchingRound, now);
            // A terminal Trip never keeps a current pickup challenge; the row
            // is revoked in the same save as the completion transition.
            PickupChallengeService.RevokeCurrent(db, trip, now);
            // Repository stages Saga/capture and outbox inside this same transaction.
            await new TripRepository(db).SaveAsync(trip, ct);
            // Idempotent membership recompute inside the completion
            // transaction; a repeated completion never duplicates the row.
            await membership.ApplyCompletionAsync(row.RiderId, now, ct).ConfigureAwait(false);
            await tx.CommitAsync(ct);
            await h.RequestServices.GetRequiredService<TripDriverDispatch>().DispatchAsync(body.OperationId, ct);
            h.Response.Headers["X-Operation-Outcome"] = "Applied";
            return Results.Ok(await SnapshotAsync(db, row, ct));
        }
        catch (Exception ex) when (Unavailable(ex, ct)) { return Error(h, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId); }
    }

    private static async Task<IResult> ArrivedAsync(Guid tripId, CommandBody body, HttpContext h,
        TripDbContext db, DriverAuthorityClient driver, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body.OperationId == Guid.Empty || body.ReservationId == Guid.Empty ||
            body.ExpectedVersion < 1 || body.MatchingRound < 0)
            return Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry);
        try
        {
            var assignment = await driver.AssignmentAsync(actor, ct);
            if (assignment is null || !RuntimeAuthentication.SessionMatches(h, assignment.SessionEpoch, assignment.SessionId))
                return Error(h, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"SELECT pg_advisory_xact_lock(hashtextextended({body.OperationId.ToString()}, 0))", ct);
            var row = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (row is null || row.AssignedDriverId != actor)
                return Error(h, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry);
            if (row.ReservationId != body.ReservationId || row.MatchingRound != body.MatchingRound)
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);

            var prior = await db.DriverOperations.FindAsync(["Arrived", body.OperationId], ct);
            if (prior is not null)
            {
                if (prior.TripId != tripId || prior.DriverId != actor ||
                    prior.ReservationId != body.ReservationId || prior.ExpectedTripVersion != body.ExpectedVersion)
                    return Error(h, 409, "IDEMPOTENCY_CONFLICT", RetryDirectives.DoNotRetry);
                h.Response.Headers["X-Operation-Outcome"] = "Replay";
                return Results.Ok(await SnapshotAsync(db, row, ct));
            }

            if (row.Version != body.ExpectedVersion)
                return Error(h, 409, "STALE_VERSION", RetryDirectives.RefreshResource);
            if (assignment.TripId != tripId || assignment.ReservationId != body.ReservationId ||
                assignment.MatchingRound != body.MatchingRound || assignment.Status != "RESERVED")
                return Error(h, 409, "STALE_ASSIGNMENT", RetryDirectives.RefreshResource);

            var trip = TripMapper.ToDomain(row);
            var now = DateTime.UtcNow;
            if (trip.State is not (TripState.DriverAccepted or TripState.ReadyToStart or TripState.DriverArrived))
                return Error(h, 409, "ARRIVAL_CONFLICT", RetryDirectives.RefreshResource);

            var command = new DriverRuntimeCommand(body.OperationId, tripId, actor, body.ReservationId,
                body.MatchingRound, assignment.Version, tripId.ToString("D"));
            db.DriverOperations.Add(new()
            {
                OperationId = body.OperationId,
                TripId = tripId,
                Kind = "Arrived",
                DriverId = actor,
                ReservationId = body.ReservationId,
                ExpectedTripVersion = body.ExpectedVersion,
                CommandJson = JsonSerializer.Serialize(command),
                CreatedAt = now,
                NextAttemptAt = now,
            });
            trip.RecordDriverArrived(actor, body.ReservationId, body.MatchingRound, now);
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            h.Response.Headers["X-Operation-Outcome"] = "Applied";
            return Results.Ok(await SnapshotAsync(db, row, ct));
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Error(h, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    private static async Task<IResult> AuthorityAsync(DriverTripAuthorityQuery query, TripDbContext db, CancellationToken ct)
    {
        // Production Start authority is granted only for the durable exact
        // Start command whose Trip already reached IN_PROGRESS (the challenge
        // was verified before that commit). Completion binds byte-for-byte to
        // the durable terminal request.
        if (query.Operation is not ("Complete" or "Start")) return Results.Ok(new DriverTripAuthorityResult(false));
        var kind = query.Operation;
        var expectedState = kind == "Complete" ? "COMPLETED" : "IN_PROGRESS";
        var c = query.Command;
        var op = await db.DriverOperations.AsNoTracking().SingleOrDefaultAsync(x => x.Kind == kind && x.OperationId == c.OperationId, ct);
        var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == c.TripId, ct);
        return Results.Ok(new DriverTripAuthorityResult(op?.Kind == kind && op.CommandJson == JsonSerializer.Serialize(c) &&
            row?.State == expectedState && row.AssignedDriverId == c.DriverId && row.ReservationId == c.ReservationId && row.MatchingRound == c.MatchingRound));
    }

    internal static async Task<TripSnapshotDto> SnapshotAsync(TripDbContext db, TripRecord row, CancellationToken ct)
    {
        TripCashCollection? cashCollection = null;
        // The current-round saga is read for every payment method. The CASH branch
        // below is the sole CASH money truth, so reading the saga only in the other
        // branch would destroy the payment-review condition server-side.
        var saga = await db.Sagas.AsNoTracking()
            .SingleOrDefaultAsync(x => x.TripId == row.TripId && x.MatchingRound == row.MatchingRound, ct);
        string payment;
        DateTime? collectedAt = null;
        if (row.State == "COMPLETED" && row.PaymentMethod == "CASH")
        {
            cashCollection = await db.CurrentCashCollections()
                .SingleOrDefaultAsync(x => x.TripId == row.TripId, ct);
            collectedAt = row.CashCollectedAt ?? cashCollection?.CollectedAt;
        }
        if (row.OnlinePaidAt is not null)
        {
            // ONLINE_PAID outranks every cash state (the shared resolver in
            // SandboxPaymentPolicy encodes the same precedence for receipts).
            payment = SandboxPaymentPolicy.OnlinePaid;
        }
        else if (row.State == "COMPLETED" && row.PaymentMethod == "CASH")
        {
            payment = SandboxPaymentPolicy.ResolvePaymentStatus(row.OnlinePaidAt, collectedAt);
        }
        else
        {
            payment = saga is null ? "UNAVAILABLE" : saga.Status == "REQUIRES_REVIEW" ? "REQUIRES_REVIEW" :
                row.State == "COMPLETED" ? saga.CaptureResolved ? "CAPTURED" : saga.CaptureKey is not null ? "CAPTURE_PENDING" : "UNAVAILABLE" :
                saga.AuthorizationResolved && saga.AuthorizationSucceeded && !saga.CancelRequested ? "AUTHORIZED" :
                saga.CurrentStep == "PAYMENT_AUTH_PENDING" ? "PENDING" : "UNAVAILABLE";
        }
        var sync = await db.DriverOperations.AsNoTracking().Where(x => x.TripId == row.TripId && x.Kind == "Complete")
            .Select(x => x.Status).SingleOrDefaultAsync(ct);
        var (pickupState, pickupExpiresAt) = await PickupChallengeService.GetStateAsync(db, row.CurrentPickupChallengeId, ct);
        return TripSnapshotDto.FromDomain(TripMapper.ToDomain(row)) with
        {
            PaymentStatus = payment,
            ReviewRequired = saga is not null && saga.Status == "REQUIRES_REVIEW",
            CashCollected = collectedAt is not null,
            CashCollectedAt = collectedAt,
            CashCollection = cashCollection is null
                ? null : DriverCashCollectionEndpoints.CashCollectionFactDto.From(cashCollection),
            DriverSynchronizationStatus = sync,
            PickupVerificationState = pickupState,
            PickupPinExpiresAt = pickupExpiresAt
        };
    }

    private static IResult Error(HttpContext h, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(code, code == "PICKUP_VERIFICATION_REQUIRED" ? "Pickup verification is required before starting." :
            "Refresh the authorized Trip or retry the same operation as directed.", retry, resourceId, h.TraceIdentifier), statusCode: status);

    private static bool Unavailable(Exception ex, CancellationToken ct) => !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or HttpRequestException or TaskCanceledException or JsonException or IOException or TimeoutException ||
         ex.InnerException is NpgsqlException);
}
