using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Security;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Driver cash-collected confirmation:
//   POST /rides/{tripId}/cash-collected
//
// The assigned Driver attests that the frozen fare was collected in cash. The
// Trips row keeps the first immutable timestamp, and the same transaction
// writes the existing durable cash_collections fact so every read surface
// (receipt, earnings, membership) observes one money truth. The endpoint is
// idempotent: a repeat returns 200 with the originally recorded timestamp.
public static class CashCollectedEndpoints
{
    public static void MapCashCollectedEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/{tripId:guid}/cash-collected", HandleAsync)
            .RequireAuthorization("Driver");
    }

    private static async Task<IResult> HandleAsync(
        Guid tripId, HttpContext http, TripDbContext db, MembershipService membership,
        CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(http.User);
        if (actor is null)
            return Error(http, 401, ErrorCodes.Unauthenticated, RetryDirectives.ReauthOrUserAction);

        try
        {
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();

            var decision = CashCollectionConfirmation.Decide(
                row is not null,
                row is not null &&
                    string.Equals(row.AssignedDriverId, actor, StringComparison.Ordinal),
                row?.State,
                row?.PaymentMethod,
                row?.CashCollectedAt);

            switch (decision)
            {
                case CashCollectionDecision.NotFound:
                    return Error(http, 404, ErrorCodes.ActiveTripNotFound, RetryDirectives.DoNotRetry);
                case CashCollectionDecision.TripNotCompleted:
                    return Error(http, 409, ErrorCodes.TripNotCompleted,
                        RetryDirectives.RefreshResource, tripId);
                case CashCollectionDecision.CashNotApplicable:
                    return Error(http, 409, ErrorCodes.CashNotApplicable,
                        RetryDirectives.DoNotRetry, tripId);
            }

            if (row!.OnlinePaidAt is not null)
                return Error(http, 409, ErrorCodes.CashNotApplicable,
                    RetryDirectives.DoNotRetry, tripId);
            var collectedAt = CashCollectionConfirmation.ResolveCollectedAt(
                row.CashCollectedAt, DateTime.UtcNow);

            if (decision == CashCollectionDecision.Confirm)
            {
                // A prior confirmation may exist only in the legacy
                // cash_collections table (a pre-backfill row or the older
                // endpoint). Adopt its timestamp and driver rather than minting
                // a second fact.
                var prior = await db.CashCollections.FindAsync([tripId], ct);
                if (prior is not null)
                {
                    collectedAt = CashCollectionConfirmation.ResolveCollectedAt(
                        prior.CollectedAt, collectedAt);
                    row.MarkCashCollected(prior.DriverId, collectedAt);
                }
                else
                {
                    row.MarkCashCollected(actor, collectedAt);
                    // A COMPLETED Trip always carries its assignment. If a
                    // legacy row somehow had no reservation, the Trips columns
                    // still carry the attestation and reads fall back to them.
                    if (row.ReservationId is { } reservationId)
                    {
                        var fare = TripMapper.ToDomain(row).Fare;
                        db.CashCollections.Add(TripCashCollection.Create(
                            tripId, Guid.NewGuid(), reservationId, row.MatchingRound,
                            actor, fare.AmountMinor, fare.Currency, collectedAt));
                    }
                }

                await db.SaveChangesAsync(ct);
                // Cash collection is the paid-trip fact for membership; the
                // recompute is idempotent and joins the same transaction.
                await membership.ApplyCompletionAsync(row.RiderId, collectedAt, ct)
                    .ConfigureAwait(false);
                await tx.CommitAsync(ct);
            }

            return Results.Ok(await DriverTripEndpoints.SnapshotAsync(db, row, ct));
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    private static IResult Error(
        HttpContext http, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(
            code,
            code switch
            {
                ErrorCodes.TripNotCompleted => "Only a completed ride can confirm cash collection.",
                ErrorCodes.CashNotApplicable => "Cash collection applies only to a cash ride.",
                _ => "Refresh the authorized Trip or retry the same operation as directed.",
            },
            retry, resourceId, http.TraceIdentifier), statusCode: status);

    private static bool Unavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or HttpRequestException or
            TaskCanceledException or System.Text.Json.JsonException or IOException or
            TimeoutException ||
            ex.InnerException is NpgsqlException);
}
