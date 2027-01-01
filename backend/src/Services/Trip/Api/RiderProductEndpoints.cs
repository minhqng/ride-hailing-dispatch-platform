using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Rider product-parity read/write surface:
//   POST /rides/{tripId}/rating  - one rating per COMPLETED owned Trip
//   GET  /rides/{tripId}/receipt - terminal Trip receipt projection
//   GET  /rides?limit&cursor     - Rider-scoped paginated history
//   GET  /driver/ratings/summary - Driver aggregate over Trip-owned ratings
// All endpoints use the existing auth policies and error envelope. Receipts
// expose client-facing facts only, never reservation/payment operation keys.
public static class RiderProductEndpoints
{
    private const long MaxTipMinor = 10_000_000;
    private const int DefaultHistoryLimit = 20;
    private const int MaxHistoryLimit = 100;

    public static void MapRiderProductEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/{tripId:guid}/rating", HandleRateAsync).RequireAuthorization("Rider");
        app.MapGet("/rides/{tripId:guid}/receipt", HandleReceiptAsync).RequireAuthorization("Rider");
        app.MapGet("/rides", HandleHistoryAsync).RequireAuthorization("Rider");
        app.MapGet("/driver/ratings/summary", HandleDriverRatingSummaryAsync).RequireAuthorization("Driver");
    }

    public sealed record RateRideBody(int Stars, long? TipMinor);

    public sealed record RideRatingDto(
        Guid TripId, int Stars, long TipMinor, string DriverId, DateTime CreatedAt);

    public sealed record ReceiptFareDto(
        long FareMinor, long TipMinor, long DiscountMinor, long TotalMinor,
        long ChargedMinor, string Currency)
    {
        public long TaxMinor { get; init; }
        public string TaxMode { get; init; } = FareSnapshot.TaxModeIncluded;
        public long CommissionMinor { get; init; }
        public long DriverNetMinor { get; init; }
        public PricingBreakdownDto? Pricing { get; init; }
        // Gross before discounts, including any pass-through charges.
        // Legacy fares are flagged by price version and have no breakdown.
        public long GrossBeforeDiscountMinor { get; init; }
        public long MembershipDiscountMinor { get; init; }
        public string TipStatus { get; init; } = TipStatusNone;
    }

    public sealed record ReceiptCashCollectionDto(
        DateTime ConfirmedAt, long CollectedAmountMinor, string ConfirmedByDriverId);

    public const string TipStatusNone = "NONE";
    public const string TipStatusRecordedNotCollected = "RECORDED_NOT_COLLECTED";
    public const string TipStatusOutOfBand = "OUT_OF_BAND";
    public const string PaymentStatusCashPendingCollection = CashCollectionConfirmation.CashPendingCollection;
    public const string PaymentStatusCashCollected = CashCollectionConfirmation.CashCollected;
    public const string PaymentStatusOnlinePaid = SandboxPaymentPolicy.OnlinePaid;

    // Tips live on the rating and have no payment operation. A cash handover
    // settles them out of band; an online payment charges only the frozen fare,
    // so a CASH trip paid online leaves its tip recorded and uncollected.
    public static string TipStatusFor(long tipMinor, bool isCash, bool onlinePaid) =>
        tipMinor == 0 ? TipStatusNone :
        isCash && !onlinePaid ? TipStatusOutOfBand : TipStatusRecordedNotCollected;

    public sealed record ReceiptPaymentDto(string Method, bool Authorized, string Status)
    {
        // The capture outcome is unresolved for the current round (reconciliation
        // or retry was exhausted). This is a payment-saga condition, not a
        // money-collected fact, so it is reported alongside Status for every
        // payment method. CASH keeps Status derived from the driver attestation
        // (the sole CASH money truth) and must never suppress this flag.
        public bool ReviewRequired { get; init; }
    }

    public sealed record TripReceiptDto(
        Guid TripId,
        string State,
        string ServiceTier,
        string PaymentMethod,
        GeoDto Pickup,
        GeoDto Dropoff,
        IReadOnlyList<GeoDto> Stops,
        double DistanceKm,
        ReceiptFareDto Fare,
        ReceiptPaymentDto Payment,
        string? DriverId,
        DateTime RequestedAt,
        DateTime? ArrivedAt,
        DateTime? CompletedAt,
        RideRatingDto? Rating)
    {
        // Present only when a driver attestation exists.
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public ReceiptCashCollectionDto? CashCollection { get; init; }

        // Cash-collected confirmation. false/null before the assigned Driver
        // attests; only then does the payment status become CASH_COLLECTED.
        public bool CashCollected { get; init; }

        public DateTime? CashCollectedAt { get; init; }

        // Sandbox online-payment fact. Additive beside the cash flags; the
        // receipt status is ONLINE_PAID whenever this is set.
        public bool OnlinePaid { get; init; }

        public DateTime? OnlinePaidAt { get; init; }
    }

    public sealed record RideHistoryItemDto(
        Guid TripId,
        string State,
        long StatusVersion,
        string ServiceTier,
        string PaymentMethod,
        GeoDto Pickup,
        GeoDto Dropoff,
        IReadOnlyList<GeoDto> Stops,
        FareDto Fare,
        DateTime CreatedAt,
        DateTime LastUpdatedAt,
        DateTime? ArrivedAt,
        DateTime? CompletedAt)
    {
        public bool CashCollected { get; init; }

        public DateTime? CashCollectedAt { get; init; }

        public bool OnlinePaid { get; init; }

        public DateTime? OnlinePaidAt { get; init; }
    }

    public sealed record RideHistoryPageDto(
        IReadOnlyList<RideHistoryItemDto> Items,
        string? NextCursor);

    public sealed record DriverRatingBucketDto(int Stars, int Count);

    public sealed record DriverRatingSummaryDto(
        string DriverId,
        int RatingCount,
        double AverageStars,
        long TipTotalMinor,
        IReadOnlyList<DriverRatingBucketDto> Distribution);

    private static async Task<IResult> HandleRateAsync(
        Guid tripId, RateRideBody? body, HttpContext http, TripDbContext db, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        if (!RiderIdentity.IsInRiderRole(http.User))
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");
        if (body is null)
            return BadRequest(http, ErrorCodes.ValidationFailed, "A rating body is required.");
        if (body.Stars is < 1 or > 5)
            return BadRequest(http, ErrorCodes.ValidationFailed, "Stars must be between 1 and 5.");
        var tipMinor = body.TipMinor ?? 0;
        if (tipMinor < 0 || tipMinor > MaxTipMinor)
            return BadRequest(http, ErrorCodes.ValidationFailed,
                $"TipMinor must be between 0 and {MaxTipMinor}.");

        try
        {
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var record = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct)).SingleOrDefault();
            if (record is null || !string.Equals(record.RiderId, riderId, StringComparison.Ordinal))
                return NotFound(http);

            if (record.State != "COMPLETED")
                return Conflict(http, "RATING_NOT_ALLOWED",
                    "Only a completed ride can be rated.", tripId, RetryDirectives.DoNotRetry);
            if (string.IsNullOrWhiteSpace(record.AssignedDriverId))
                return Conflict(http, "RATING_NOT_ALLOWED",
                    "The completed ride has no Driver to rate.", tripId, RetryDirectives.DoNotRetry);

            var existing = await db.Ratings.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            if (existing is not null)
            {
                if (existing.Stars == body.Stars && existing.TipMinor == tipMinor)
                {
                    return Results.Ok(ToDto(existing));
                }

                return Conflict(http, "RATING_CONFLICT",
                    "This ride already has a different rating.", tripId, RetryDirectives.DoNotRetry);
            }

            var rating = TripRating.Create(
                tripId, riderId, record.AssignedDriverId, body.Stars, tipMinor, DateTime.UtcNow);
            db.Ratings.Add(rating);
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
            return Results.Created($"/rides/{tripId}/rating", ToDto(rating));
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (DbUpdateException)
        {
            return Conflict(http, "RATING_CONFLICT",
                "This ride already has a rating.", tripId, RetryDirectives.RefreshResource);
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleReceiptAsync(
        Guid tripId, HttpContext http, TripDbContext db, CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        if (!RiderIdentity.IsInRiderRole(http.User))
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");

        try
        {
            var record = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            if (record is null || !string.Equals(record.RiderId, riderId, StringComparison.Ordinal))
                return NotFound(http);

            // Terminal only: active rides have no receipt truth yet.
            if (record.State is not ("COMPLETED" or "CANCELLED" or "MATCH_FAILED"))
                return Conflict(http, "RECEIPT_NOT_AVAILABLE",
                    "The ride is not terminal; a receipt is not available yet.",
                    tripId, RetryDirectives.RefreshResource);

            var rating = await db.Ratings.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var saga = await db.Sagas.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId && x.MatchingRound == record.MatchingRound, ct);
            // Completed cash remains unconfirmed until the current driver attests.
            var cashCollection = record.State == "COMPLETED" && record.PaymentMethod == "CASH"
                ? await db.CurrentCashCollections().SingleOrDefaultAsync(x => x.TripId == tripId, ct)
                : null;
            // The Trips columns are the read-side truth; the legacy fact is a
            // backfilled fallback for rows confirmed before the columns existed.
            var cashCollectedAt = record.CashCollectedAt ?? cashCollection?.CollectedAt;

            var domain = TripMapper.ToDomain(record);
            var tip = rating?.TipMinor ?? 0;
            var discount = domain.Fare.PromoDiscountMinor;
            var total = domain.Fare.AmountMinor + tip;
            var completed = record.State == "COMPLETED";
            var isCash = string.Equals(record.PaymentMethod, "CASH", StringComparison.Ordinal);
            var onlinePaidAt = record.OnlinePaidAt;

            // Only the current-round attestation or simulator capture contributes
            // to the charged amount, according to the payment method.
            string paymentStatus;
            long chargedMinor;
            if (onlinePaidAt is not null)
            {
                // ONLINE_PAID is the highest-precedence money state; the
                // sandbox gateway charges exactly the frozen fare.
                paymentStatus = PaymentStatusOnlinePaid;
                chargedMinor = domain.Fare.AmountMinor;
            }
            else if (!completed)
            {
                paymentStatus = "NOT_CHARGED";
                chargedMinor = 0;
            }
            else if (isCash)
            {
                paymentStatus = SandboxPaymentPolicy.ResolvePaymentStatus(
                    onlinePaidAt, cashCollectedAt);
                chargedMinor = cashCollectedAt is not null
                    ? cashCollection?.CollectedAmountMinor ?? domain.Fare.AmountMinor
                    : 0;
            }
            else if (saga is not null && saga.Status == "REQUIRES_REVIEW")
            {
                paymentStatus = "REQUIRES_REVIEW";
                chargedMinor = 0;
            }
            else if (saga?.CaptureResolved == true)
            {
                // The simulator captures the frozen fare. A tip is recorded
                // separately on the rating and has no capture operation.
                paymentStatus = "CAPTURED";
                chargedMinor = domain.Fare.AmountMinor;
            }
            else if (saga?.CaptureKey is not null)
            {
                paymentStatus = "CAPTURE_PENDING";
                chargedMinor = 0;
            }
            else if (record.IsPaymentAuthorized)
            {
                paymentStatus = "AUTHORIZED";
                chargedMinor = 0;
            }
            else
            {
                paymentStatus = "NOT_AUTHORIZED";
                chargedMinor = 0;
            }

            var tipStatus = TipStatusFor(tip, isCash, onlinePaidAt is not null);

            var distanceKm = domain.Fare.DistanceMeters > 0
                ? domain.Fare.DistanceMeters / 1000.0
                : P0FarePolicy.HaversineMeters(
                    domain.Pickup.Latitude, domain.Pickup.Longitude,
                    domain.Dropoff.Latitude, domain.Dropoff.Longitude) / 1000.0;

            var receiptFare = new ReceiptFareDto(
                domain.Fare.AmountMinor, tip, discount, total,
                chargedMinor, domain.Fare.Currency)
            {
                TaxMinor = domain.Fare.TaxMinor,
                TaxMode = domain.Fare.TaxMode,
                CommissionMinor = domain.Fare.CommissionMinor,
                DriverNetMinor = domain.Fare.EffectiveDriverNetMinor,
                Pricing = PricingBreakdownDto.From(domain.Fare),
                GrossBeforeDiscountMinor = domain.Fare.HasBreakdown
                    ? checked(domain.Fare.SubtotalMinor + domain.Fare.SurgeMinor +
                        domain.Fare.TollMinor + domain.Fare.ParkingMinor + domain.Fare.WaitingMinor)
                    : domain.Fare.AmountMinor,
                MembershipDiscountMinor = domain.Fare.MembershipDiscountMinor,
                TipStatus = tipStatus,
            };

            return Results.Ok(new TripReceiptDto(
                domain.TripId,
                TripStateRules.ToCanonicalName(domain.State),
                domain.ServiceTier,
                domain.PaymentMethod,
                new GeoDto(domain.Pickup.Latitude, domain.Pickup.Longitude),
                new GeoDto(domain.Dropoff.Latitude, domain.Dropoff.Longitude),
                domain.Stops.Select(stop => new GeoDto(stop.Latitude, stop.Longitude)).ToArray(),
                distanceKm,
                receiptFare,
                new ReceiptPaymentDto(domain.PaymentMethod, domain.IsPaymentAuthorized, paymentStatus)
                {
                    ReviewRequired = saga is not null && saga.Status == "REQUIRES_REVIEW",
                },
                domain.AssignedDriverId,
                domain.CreatedAt,
                domain.ArrivedAt,
                domain.CompletedAt,
                rating is null ? null : ToDto(rating))
            {
                CashCollection = cashCollection is not null
                    ? new ReceiptCashCollectionDto(
                        cashCollection.CollectedAt, cashCollection.CollectedAmountMinor,
                        cashCollection.DriverId)
                    : cashCollectedAt is { } collected
                        ? new ReceiptCashCollectionDto(collected, domain.Fare.AmountMinor,
                            record.CashCollectedBy ?? record.AssignedDriverId ?? string.Empty)
                        : null,
                CashCollected = cashCollectedAt is not null,
                CashCollectedAt = cashCollectedAt,
                OnlinePaid = onlinePaidAt is not null,
                OnlinePaidAt = onlinePaidAt,
            });
        }
        catch (TripDataException)
        {
            return InfrastructureFailure(http);
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleHistoryAsync(
        HttpContext http, TripDbContext db, CancellationToken ct,
        int? limit = null, string? cursor = null)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");
        if (!RiderIdentity.IsInRiderRole(http.User))
            return Forbidden(http, ErrorCodes.Forbidden, "The Rider role is required.");

        var pageSize = limit ?? DefaultHistoryLimit;
        if (pageSize is < 1 or > MaxHistoryLimit)
            return BadRequest(http, ErrorCodes.ValidationFailed,
                $"limit must be between 1 and {MaxHistoryLimit}.");

        DateTime? cursorAt = null;
        Guid? cursorId = null;
        if (!string.IsNullOrWhiteSpace(cursor))
        {
            if (!TryDecodeCursor(cursor, out var at, out var id))
                return BadRequest(http, ErrorCodes.ValidationFailed, "cursor is invalid.");
            cursorAt = at;
            cursorId = id;
        }

        try
        {
            List<TripRecord> rows;
            if (cursorAt is { } afterAt && cursorId is { } afterId)
            {
                rows = await db.Trips.FromSqlInterpolated($"""
                    SELECT * FROM trips
                    WHERE rider_id = {riderId}
                      AND (created_at < {afterAt} OR (created_at = {afterAt} AND trip_id < {afterId}))
                    ORDER BY created_at DESC, trip_id DESC
                    LIMIT {pageSize + 1}
                    """).AsNoTracking().ToListAsync(ct);
            }
            else
            {
                rows = await db.Trips.FromSqlInterpolated($"""
                    SELECT * FROM trips
                    WHERE rider_id = {riderId}
                    ORDER BY created_at DESC, trip_id DESC
                    LIMIT {pageSize + 1}
                    """).AsNoTracking().ToListAsync(ct);
            }

            var hasMore = rows.Count > pageSize;
            if (hasMore) rows = rows.Take(pageSize).ToList();

            var items = new List<RideHistoryItemDto>(rows.Count);
            foreach (var row in rows)
            {
                var domain = TripMapper.ToDomain(row);
                var cashCollectedAt = string.Equals(row.State, "COMPLETED", StringComparison.Ordinal) &&
                    string.Equals(row.PaymentMethod, "CASH", StringComparison.Ordinal)
                        ? row.CashCollectedAt
                        : null;
                var onlinePaidAt = row.OnlinePaidAt;
                items.Add(new RideHistoryItemDto(
                    domain.TripId,
                    TripStateRules.ToCanonicalName(domain.State),
                    domain.Version,
                    domain.ServiceTier,
                    domain.PaymentMethod,
                    new GeoDto(domain.Pickup.Latitude, domain.Pickup.Longitude),
                    new GeoDto(domain.Dropoff.Latitude, domain.Dropoff.Longitude),
                    domain.Stops.Select(stop => new GeoDto(stop.Latitude, stop.Longitude)).ToArray(),
                    new FareDto(domain.Fare.AmountMinor, domain.Fare.Currency,
                        domain.Fare.PriceVersion, domain.Fare.FrozenAt),
                    domain.CreatedAt,
                    domain.UpdatedAt,
                    domain.ArrivedAt,
                    domain.CompletedAt)
                {
                    CashCollected = cashCollectedAt is not null,
                    CashCollectedAt = cashCollectedAt,
                    OnlinePaid = onlinePaidAt is not null,
                    OnlinePaidAt = onlinePaidAt,
                });
            }

            var next = hasMore && rows.Count > 0
                ? EncodeCursor(rows[^1].CreatedAt, rows[^1].TripId)
                : null;
            return Results.Ok(new RideHistoryPageDto(items, next));
        }
        catch (TripDataException)
        {
            return InfrastructureFailure(http);
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleDriverRatingSummaryAsync(
        HttpContext http, TripDbContext db, CancellationToken ct)
    {
        var driverId = RideHailing.Security.RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId))
            return Unauthorized(http, ErrorCodes.Unauthenticated, "Authentication is required.");

        try
        {
            var rows = await db.Ratings.AsNoTracking()
                .Where(x => x.DriverId == driverId)
                .Select(x => new { x.Stars, x.TipMinor })
                .ToListAsync(ct);
            var distribution = Enumerable.Range(1, 5)
                .Select(stars => new DriverRatingBucketDto(stars, rows.Count(x => x.Stars == stars)))
                .ToList();
            return Results.Ok(new DriverRatingSummaryDto(
                driverId,
                rows.Count,
                rows.Count == 0 ? 0 : rows.Average(x => x.Stars),
                rows.Sum(x => x.TipMinor),
                distribution));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static RideRatingDto ToDto(TripRating rating) => new(
        rating.TripId, rating.Stars, rating.TipMinor, rating.DriverId, rating.CreatedAt);

    private static string EncodeCursor(DateTime createdAtUtc, Guid tripId)
    {
        var raw = $"{createdAtUtc.Ticks:D}|{tripId:D}";
        return Convert.ToBase64String(Encoding.UTF8.GetBytes(raw))
            .TrimEnd('=').Replace('+', '-').Replace('/', '_');
    }

    private static bool TryDecodeCursor(string cursor, out DateTime createdAtUtc, out Guid tripId)
    {
        createdAtUtc = default;
        tripId = default;
        try
        {
            var padded = cursor.Replace('-', '+').Replace('_', '/');
            padded += new string('=', (4 - padded.Length % 4) % 4);
            var raw = Encoding.UTF8.GetString(Convert.FromBase64String(padded));
            var parts = raw.Split('|');
            if (parts.Length != 2 ||
                !long.TryParse(parts[0], out var ticks) ||
                !Guid.TryParse(parts[1], out tripId))
                return false;
            createdAtUtc = new DateTime(ticks, DateTimeKind.Utc);
            return true;
        }
        catch (FormatException)
        {
            return false;
        }
    }

    private static bool IsUnavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is Npgsql.NpgsqlException or DbUpdateException or InvalidOperationException or
         TimeoutException);

    private static IResult NotFound(HttpContext http) =>
        Results.NotFound(new ErrorEnvelope(
            ErrorCodes.ActiveTripNotFound,
            "The Trip does not exist for the Rider.",
            RetryDirectives.DoNotRetry,
            null,
            http.TraceIdentifier));

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));

    private static IResult Conflict(
        HttpContext http, string code, string message, Guid tripId, string retry) =>
        Results.Conflict(new ErrorEnvelope(code, message, retry, tripId, http.TraceIdentifier));

    private static IResult Unauthorized(HttpContext http, string code, string message) =>
        Results.Json(new ErrorEnvelope(
            code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status401Unauthorized);

    private static IResult Forbidden(HttpContext http, string code, string message) =>
        Results.Json(new ErrorEnvelope(
            code, message, RetryDirectives.ReauthOrUserAction, null, http.TraceIdentifier),
            statusCode: StatusCodes.Status403Forbidden);

    private static IResult InfrastructureFailure(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.InfrastructureError,
            "The operation could not be completed.",
            RetryDirectives.RetrySameCommand,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status500InternalServerError);
}
