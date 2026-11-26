using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using RideHailing.Security;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Driver-facing offer surface (docs/02 §10.5: GET /driver-offers/current,
// POST /rides/{tripId}/reject). Trip owns the workflow projection and records
// the reject/expiry outcome; Driver remains the sole reservation authority.
public static class DriverOfferEndpoints
{
    public sealed record RejectBody(
        Guid ReservationId,
        int MatchingRound,
        int ExpectedVersion,
        string CorrelationId,
        string Reason);

    public sealed record DriverOfferDto(
        Guid TripId,
        Guid ReservationId,
        int MatchingRound,
        int DriverVersion,
        string CorrelationId,
        DateTime ExpiresAt,
        string State);

    public sealed record CurrentOfferReply(
        string Outcome,
        DriverOfferDto? Offer,
        DateTime ServerTime);

    public sealed record RejectReply(string Outcome, long? StatusVersion, DateTime ServerTime);

    public static void MapDriverOfferEndpoints(this WebApplication app)
    {
        app.MapGet("/driver-offers/current", CurrentAsync).RequireAuthorization("Driver");
        app.MapPost("/rides/{tripId:guid}/reject", RejectAsync).RequireAuthorization("Driver");
    }

    private static async Task<IResult> CurrentAsync(HttpContext http, TripDbContext db,
        DriverAuthorityClient driver, IConfiguration configuration, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(http.User);
        if (actor is null) return Error(http, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        try
        {
            var assignment = await driver.AssignmentAsync(actor, ct);
            var now = DateTime.UtcNow;
            if (assignment is null || assignment.Status != "RESERVED" ||
                assignment.TripId is not { } tripId || assignment.ReservationId is not { } reservationId ||
                assignment.MatchingRound is not { } round)
                return Results.Ok(new CurrentOfferReply("NONE", null, now));

            if (!RuntimeAuthentication.SessionMatches(http.User, assignment.SessionEpoch, assignment.SessionId))
                return Error(http, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            // Reserved without Driver's authoritative start time cannot yield
            // an expiry. Fail closed instead of inventing a deadline or
            // reporting a false canonical absence.
            if (assignment.ReservedAt is not { } reservedAt)
                return Error(http, 503, "OFFER_EXPIRY_UNAVAILABLE", RetryDirectives.RetrySameCommand);

            var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var policy = DriverOfferPolicy.FromConfiguration(configuration);
            var expiresAt = policy.ExpiresAt(reservedAt);
            var state = DriverOfferProjection.Evaluate(assignment.DriverId, assignment.Status,
                assignment.TripId, assignment.ReservationId, assignment.MatchingRound, tripId, actor,
                row?.State, row?.AssignedDriverId, row?.ReservationId, row?.MatchingRound ?? -1,
                now, expiresAt);

            if (state == DriverOfferProjectionState.None)
                return Results.Ok(new CurrentOfferReply("NONE", null, now));

            var offer = new DriverOfferDto(tripId, reservationId, round, assignment.Version,
                DriverOfferPolicy.CorrelationId(reservationId), expiresAt,
                state == DriverOfferProjectionState.Expired ? "EXPIRED" : "CURRENT");
            return Results.Ok(new CurrentOfferReply(offer.State, offer, now));
        }
        catch (Exception ex) when (!ct.IsCancellationRequested &&
            ex is HttpRequestException or TaskCanceledException or System.Text.Json.JsonException or Npgsql.NpgsqlException)
        {
            return Error(http, 503, "DEPENDENCY_UNAVAILABLE", RetryDirectives.RetrySameCommand);
        }
    }

    private static async Task<IResult> RejectAsync(Guid tripId, RejectBody? body, HttpContext http,
        TripDbContext db, DbContextOptions<TripDbContext> options, DriverAuthorityClient driver,
        IConfiguration configuration, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(http.User);
        if (actor is null) return Error(http, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body is null || body.ReservationId == Guid.Empty || body.MatchingRound < 0 ||
            body.ExpectedVersion < 1 || string.IsNullOrWhiteSpace(body.CorrelationId) ||
            body.CorrelationId.Length > 128 || body.Reason is not ("REJECTED" or "EXPIRED"))
            return Error(http, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry);

        try
        {
            var assignment = await driver.AssignmentAsync(actor, ct);
            var now = DateTime.UtcNow;
            if (assignment is null || assignment.Status != "RESERVED" ||
                assignment.TripId != tripId || assignment.ReservationId != body.ReservationId ||
                assignment.MatchingRound != body.MatchingRound ||
                assignment.Version != body.ExpectedVersion)
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);
            if (!RuntimeAuthentication.SessionMatches(http.User, assignment.SessionEpoch, assignment.SessionId))
                return Error(http, 403, "DRIVER_SESSION_INVALID", RetryDirectives.ReauthOrUserAction);
            if (!string.Equals(body.CorrelationId, DriverOfferPolicy.CorrelationId(body.ReservationId),
                    StringComparison.Ordinal))
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);

            var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            if (row is null || row.State != "DRIVER_RESERVED" ||
                !string.Equals(row.AssignedDriverId, actor, StringComparison.Ordinal) ||
                row.ReservationId != body.ReservationId || row.MatchingRound != body.MatchingRound)
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);

            if (assignment.ReservedAt is not { } reservedAt)
                return Error(http, 503, "OFFER_EXPIRY_UNAVAILABLE", RetryDirectives.RetrySameCommand, tripId);
            var expiry = DriverOfferPolicy.FromConfiguration(configuration);
            var expiresAt = expiry.ExpiresAt(reservedAt);
            var expired = expiry.IsExpired(now, expiresAt);
            // The server decides expiry. A client may request EXPIRED only after
            // the server window ended; a REJECT that arrives after expiry is
            // recorded as an expiry, never as a fresh rejection.
            if (body.Reason == "EXPIRED" && !expired)
                return Error(http, 409, "OFFER_NOT_EXPIRED", RetryDirectives.RefreshResource, tripId);

            // Durable obligation before any remote effect. If the process dies
            // after this commit, the cleanup executor still releases exactly
            // this reservation.
            await using (var obligationTx = await db.Database.BeginTransactionAsync(ct))
            {
                await db.Trips.FromSqlInterpolated(
                    $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").LoadAsync(ct);
                await TripCleanupStore.AddAsync(db, tripId, "ReleaseReservation",
                    body.ReservationId.ToString("D"), actor, body.MatchingRound, now, ct);
                await db.SaveChangesAsync(ct);
                await obligationTx.CommitAsync(ct);
            }

            var effectiveReason = expired ? "expired" : "rejected";
            var command = new DriverRuntimeCommand(body.ReservationId, tripId, actor,
                body.ReservationId, body.MatchingRound, body.ExpectedVersion,
                DriverOfferPolicy.CorrelationId(body.ReservationId), ReleaseReason: effectiveReason);
            var release = await driver.ExecuteAsync("Release", command, ct);
            if (release.Outcome == "UnknownOutcome" || release.Outcome == "DependencyUnavailable")
                return Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
            if (release.Outcome != "Applied" && release.Outcome != "Replay")
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);

            return await ConcludeAsync(tripId, actor, body.ReservationId, body.MatchingRound, expired, ct, options, http);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested &&
            ex is HttpRequestException or TaskCanceledException or System.Text.Json.JsonException or Npgsql.NpgsqlException)
        {
            return Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    private static async Task<IResult> ConcludeAsync(Guid tripId, string driverId, Guid reservationId,
        int round, bool expired, CancellationToken ct, DbContextOptions<TripDbContext> options, HttpContext http)
    {
        var now = DateTime.UtcNow;
        try
        {
            await using var db = new TripDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (row is null) return Error(http, 404, "ACTIVE_TRIP_NOT_FOUND", RetryDirectives.DoNotRetry, tripId);

            if (row.State == "MATCHING" && row.AssignedDriverId is null && row.ReservationId is null &&
                row.MatchingRound >= round)
            {
                await tx.RollbackAsync(ct);
                return Results.Ok(new RejectReply("AlreadyResolved", row.Version, now));
            }
            if (row.State != "DRIVER_RESERVED" ||
                !string.Equals(row.AssignedDriverId, driverId, StringComparison.Ordinal) ||
                row.ReservationId != reservationId || row.MatchingRound != round)
            {
                await tx.RollbackAsync(ct);
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);
            }

            var trip = TripMapper.ToDomain(row);
            var cleanup = await db.CleanupIntents.FindAsync([tripId, "ReleaseReservation", reservationId.ToString("D")], ct);
            if (cleanup is null || cleanup.DriverId != driverId || cleanup.MatchingRound != round)
            {
                await tx.RollbackAsync(ct);
                return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);
            }
            cleanup.ConfirmedAt ??= now;
            PickupChallengeService.RevokeCurrent(db, trip, now);
            if (trip.RescueCount == 0)
            {
                if (trip.ConcludePreAcceptanceRelease(driverId, reservationId, round, now))
                    await TripWorkflow.StageOrdinaryRematchRequestAsync(db, trip, reservationId, now, ct);
            }
            else
            {
                trip.CancelAfterReplacementRelease(driverId, reservationId, round, now);
                await TripWorkflow.StageMatchingCancellationRequestAsync(db, trip, now, ct);
            }
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            return Results.Ok(new RejectReply(expired ? "Expired" : "Rejected", trip.Version, now));
        }
        catch (TripConcurrencyConflictException)
        {
            return Error(http, 409, "STALE_OFFER", RetryDirectives.RefreshResource, tripId);
        }
    }

    private static IResult Error(HttpContext http, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(code,
            "The current offer changed; refresh the authoritative offer before acting.",
            retry, resourceId, http.TraceIdentifier), statusCode: status);
}
