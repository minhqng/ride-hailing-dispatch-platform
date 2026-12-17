using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Security;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Cash confirmation records a driver's attestation of the frozen fare.
// Driver authority releases its reservation on completion, so the endpoint
// checks the current session with Driver and locks the durable Trip assignment.
// The first confirmation is immutable. An exact retry returns that fact.
public static class DriverCashCollectionEndpoints
{
    public sealed record ConfirmCashCollectionBody(
        Guid OperationId,
        Guid ReservationId,
        int MatchingRound,
        long ExpectedVersion,
        long? CollectedAmountMinor = null);

    public sealed record CashCollectionFactDto(
        Guid TripId,
        DateTime ConfirmedAt,
        long CollectedAmountMinor,
        string Currency,
        string ConfirmedByDriverId)
    {
        public Guid OperationId { get; init; }
        public Guid ReservationId { get; init; }
        public int MatchingRound { get; init; }

        internal static CashCollectionFactDto From(TripCashCollection fact) => new(
            fact.TripId, fact.CollectedAt, fact.CollectedAmountMinor, fact.Currency, fact.DriverId)
        {
            OperationId = fact.OperationId,
            ReservationId = fact.ReservationId,
            MatchingRound = fact.MatchingRound,
        };
    }

    // Return the durable fact with the state so clients can reconcile retries.
    public sealed record CashCollectionResultDto(
        Guid TripId,
        string State,
        string PaymentMethod,
        string PaymentStatus,
        int MatchingRound,
        Guid ReservationId,
        CashCollectionFactDto CashCollection);

    public static void MapDriverCashCollectionEndpoints(this WebApplication app)
    {
        app.MapPost("/driver/rides/{tripId:guid}/cash-collection",
            (Guid tripId, ConfirmCashCollectionBody? body, HttpContext h, TripDbContext db,
             DriverAuthorityClient driver, MembershipService membership, CancellationToken ct) =>
            ConfirmAsync(tripId, body, h, db, driver, membership, ct)).RequireAuthorization("Driver");
    }

    private static async Task<IResult> ConfirmAsync(
        Guid tripId, ConfirmCashCollectionBody? body, HttpContext h, TripDbContext db,
        DriverAuthorityClient driver, MembershipService membership, CancellationToken ct)
    {
        var actor = RuntimeAuthentication.Subject(h.User);
        if (actor is null) return Error(h, 401, "UNAUTHENTICATED", RetryDirectives.ReauthOrUserAction);
        if (body is null || body.OperationId == Guid.Empty || body.ReservationId == Guid.Empty ||
            body.ExpectedVersion < 1 || body.MatchingRound < 0 ||
            (body.CollectedAmountMinor is { } amount && amount < 0))
            return Error(h, 400, "VALIDATION_FAILED", RetryDirectives.DoNotRetry);
        try
        {
            // Session fence: the synchronous authority query precedes the local
            // transaction (same ordering as Start/Complete). After completion the
            // Driver row no longer carries the reservation, but the session
            // epoch/id remain the driver's current device identity.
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
            if (row.Version != body.ExpectedVersion)
                return Error(h, 409, "STALE_VERSION", RetryDirectives.RefreshResource);

            if (row.State != "COMPLETED")
                return Error(h, 409, "CASH_CONFIRMATION_CONFLICT", RetryDirectives.RefreshResource, tripId);
            if (row.OnlinePaidAt is not null || !string.Equals(row.PaymentMethod, "CASH", StringComparison.Ordinal))
                return Error(h, 409, "CASH_CONFIRMATION_CONFLICT", RetryDirectives.DoNotRetry, tripId);

            // Cash tips are outside the app and do not alter the frozen fare.
            var fare = TripMapper.ToDomain(row).Fare;
            if (body.CollectedAmountMinor is { } collected && collected != fare.AmountMinor)
                return Error(h, 409, "CASH_CONFIRMATION_CONFLICT", RetryDirectives.DoNotRetry, tripId);

            var prior = await db.CashCollections.FindAsync([tripId], ct);
            if (prior is not null)
            {
                if (prior.OperationId != body.OperationId ||
                    prior.ReservationId != body.ReservationId ||
                    prior.MatchingRound != body.MatchingRound ||
                    prior.DriverId != actor || prior.CollectedAmountMinor != fare.AmountMinor)
                    return Error(h, 409, "CASH_CONFIRMATION_CONFLICT", RetryDirectives.DoNotRetry, tripId);
                // Keep the Trips cash-collected columns in lockstep with the
                // durable fact; a pre-migration row may still be unset.
                if (row.CashCollectedAt is null)
                {
                    row.MarkCashCollected(prior.DriverId, prior.CollectedAt);
                    await db.SaveChangesAsync(ct);
                }
                h.Response.Headers["X-Operation-Outcome"] = "Replay";
                return Results.Ok(ToResult(row, prior));
            }

            var now = CashCollectionConfirmation.ResolveCollectedAt(null, DateTime.UtcNow);
            var fact = TripCashCollection.Create(
                tripId, body.OperationId, body.ReservationId, body.MatchingRound,
                actor, fare.AmountMinor, fare.Currency, now);
            db.CashCollections.Add(fact);
            // The Trips columns and the durable fact are written in one unit.
            row.MarkCashCollected(actor, now);
            await db.SaveChangesAsync(ct);
            // Recompute paid-trip membership in the same transaction as the attestation.
            await membership.ApplyCompletionAsync(row.RiderId, now, ct).ConfigureAwait(false);
            await tx.CommitAsync(ct);
            h.Response.Headers["X-Operation-Outcome"] = "Applied";
            return Results.Ok(ToResult(row, fact));
        }
        catch (DbUpdateException ex) when (ex.InnerException is PostgresException
            {
                SqlState: PostgresErrorCodes.UniqueViolation,
                ConstraintName: "PK_cash_collections" or "IX_cash_collections_operation_id",
            })
        {
            return Error(h, 409, "CASH_CONFIRMATION_CONFLICT", RetryDirectives.ReconcileExisting, tripId);
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Error(h, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    private static CashCollectionResultDto ToResult(TripRecord row, TripCashCollection fact) => new(
        row.TripId,
        row.State,
        row.PaymentMethod,
        RiderProductEndpoints.PaymentStatusCashCollected,
        row.MatchingRound,
        // The fence above already proved row.ReservationId equals the
        // non-empty command body, so the null-assignment case never reaches here.
        row.ReservationId ?? Guid.Empty,
        CashCollectionFactDto.From(fact));

    private static IResult Error(HttpContext h, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(code,
            code == "CASH_CONFIRMATION_CONFLICT"
                ? "Cash collection cannot be confirmed for this ride."
                : "Refresh the authorized Trip or retry the same operation as directed.",
            retry, resourceId, h.TraceIdentifier), statusCode: status);

    private static bool Unavailable(Exception ex, CancellationToken ct) => !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or HttpRequestException or TaskCanceledException or
         System.Text.Json.JsonException or IOException or TimeoutException ||
         ex.InnerException is NpgsqlException);
}
