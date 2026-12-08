using System.Text;
using Microsoft.EntityFrameworkCore;
using RideHailing.Security;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Driver earnings projection derived ONLY from Trip-owned rows:
//   - the Trip must be COMPLETED and assigned to the authenticated Driver;
//   - fare comes from the frozen FareSnapshot on that Trip;
//   - tip comes from the Trip-owned Rider rating;
//   - collection derives from the current-round simulator capture or the
//     current driver's cash attestation, according to the payment method.
// These amounts are projected earnings.
public static class DriverEarningsEndpoints
{
    private const int DefaultDays = 30;
    private const int MaxDays = 365;
    private const int DefaultTripsLimit = 20;
    private const int MaxTripsLimit = 100;

    public static void MapDriverEarningsEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/earnings/summary", HandleSummaryAsync).RequireAuthorization("Driver");
        app.MapGet("/driver/earnings/daily", HandleDailyAsync).RequireAuthorization("Driver");
        app.MapGet("/driver/earnings/trips", HandleTripsAsync).RequireAuthorization("Driver");
    }

    public sealed record TierEarningsDto(
        string ServiceTier, int Trips, long GrossFareMinor, long TipsMinor, long TotalMinor)
    {
        public long TaxMinor { get; init; }
        public long CommissionMinor { get; init; }
        public long DriverNetMinor { get; init; }
        public long NetTotalMinor { get; init; }
        public int LegacyTrips { get; init; }
    }

    public sealed record DriverEarningsSummaryDto(
        string DriverId,
        string Currency,
        DateTime From,
        DateTime To,
        int CompletedTrips,
        int PaymentAuthorizedTrips,
        int CapturedTrips,
        long GrossFareMinor,
        long TipsMinor,
        long TotalMinor,
        IReadOnlyList<TierEarningsDto> ByServiceTier)
    {
        public long TaxMinor { get; init; }
        public long CommissionMinor { get; init; }
        public long DriverNetMinor { get; init; }
        public long NetTotalMinor { get; init; }
        public int LegacyTrips { get; init; }
    }

    public sealed record DailyEarningsDto(
        string Date,
        int Trips,
        int PaymentAuthorizedTrips,
        int CapturedTrips,
        long GrossFareMinor,
        long TipsMinor,
        long TotalMinor)
    {
        public long TaxMinor { get; init; }
        public long CommissionMinor { get; init; }
        public long DriverNetMinor { get; init; }
        public long NetTotalMinor { get; init; }
        public int LegacyTrips { get; init; }
    }

    public sealed record DriverDailyEarningsDto(
        string DriverId,
        string Currency,
        DateTime From,
        DateTime To,
        IReadOnlyList<DailyEarningsDto> Days);

    // The price version identifies legacy fares without a commission or tax breakdown.
    public sealed record DriverEarningsTripDto(
        Guid TripId,
        DateTime CompletedAt,
        string ServiceTier,
        string PaymentMethod,
        long FareMinor,
        long TaxMinor,
        long CommissionMinor,
        long DriverNetMinor,
        long TipMinor,
        string TipStatus,
        string PaymentStatus,
        bool CashConfirmed,
        string PriceVersion,
        string Currency)
    {
        // Same payment-saga condition as the receipt and the driver snapshot: the
        // current round's capture outcome is unresolved. Reported for every payment
        // method; CASH keeps its attestation-derived PaymentStatus and never
        // suppresses this flag.
        public bool ReviewRequired { get; init; }

        // Sandbox online-payment fact, additive beside CashConfirmed.
        public bool OnlinePaid { get; init; }

        public DateTime? OnlinePaidAt { get; init; }
    }

    public sealed record DriverEarningsTripsPageDto(
        IReadOnlyList<DriverEarningsTripDto> Items,
        string? NextCursor);

    private sealed record EarningRow(
        Guid TripId, string ServiceTier, string Currency, long FareMinor,
        bool Authorized, bool Captured, DateTime OccurredAt, long TipMinor,
        long TaxMinor, long CommissionMinor, long DriverNetMinor, bool IsLegacy,
        bool OnlinePaid);

    private static async Task<IResult> HandleSummaryAsync(
        HttpContext http, TripDbContext db, CancellationToken ct, int? days = null)
    {
        if (!TryWindow(http, days, out var from, out var to, out var error))
            return error!;

        var driverId = RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId))
            return Unauthorized(http);

        try
        {
            var rows = await LoadAsync(db, driverId, from, to, ct);
            var currency = rows.Count == 0 ? "VND" : rows[0].Currency;
            var tax = rows.Sum(x => x.TaxMinor);
            var commission = rows.Sum(x => x.CommissionMinor);
            var driverNet = rows.Sum(x => x.DriverNetMinor);
            var tips = rows.Sum(x => x.TipMinor);
            var byTier = rows
                .GroupBy(x => x.ServiceTier)
                .OrderBy(g => g.Key, StringComparer.Ordinal)
                .Select(g => new TierEarningsDto(
                    g.Key, g.Count(), g.Sum(x => x.FareMinor), g.Sum(x => x.TipMinor),
                    g.Sum(x => x.FareMinor + x.TipMinor))
                {
                    TaxMinor = g.Sum(x => x.TaxMinor),
                    CommissionMinor = g.Sum(x => x.CommissionMinor),
                    DriverNetMinor = g.Sum(x => x.DriverNetMinor),
                    NetTotalMinor = g.Sum(x => x.DriverNetMinor + x.TipMinor),
                    LegacyTrips = g.Count(x => x.IsLegacy),
                })
                .ToList();

            return Results.Ok(new DriverEarningsSummaryDto(
                driverId,
                currency,
                from,
                to,
                rows.Count,
                rows.Count(x => x.Authorized),
                rows.Count(x => x.Captured),
                rows.Sum(x => x.FareMinor),
                tips,
                rows.Sum(x => x.FareMinor + x.TipMinor),
                byTier)
            {
                TaxMinor = tax,
                CommissionMinor = commission,
                DriverNetMinor = driverNet,
                NetTotalMinor = driverNet + tips,
                LegacyTrips = rows.Count(x => x.IsLegacy),
            });
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    private static async Task<IResult> HandleDailyAsync(
        HttpContext http, TripDbContext db, CancellationToken ct, int? days = null)
    {
        if (!TryWindow(http, days, out var from, out var to, out var error))
            return error!;

        var driverId = RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId))
            return Unauthorized(http);

        try
        {
            var rows = await LoadAsync(db, driverId, from, to, ct);
            var currency = rows.Count == 0 ? "VND" : rows[0].Currency;
            var byDay = rows
                .GroupBy(x => x.OccurredAt.Date)
                .OrderByDescending(g => g.Key)
                .Select(g => new DailyEarningsDto(
                    g.Key.ToString("yyyy-MM-dd"),
                    g.Count(),
                    g.Count(x => x.Authorized),
                    g.Count(x => x.Captured),
                    g.Sum(x => x.FareMinor),
                    g.Sum(x => x.TipMinor),
                    g.Sum(x => x.FareMinor + x.TipMinor))
                {
                    TaxMinor = g.Sum(x => x.TaxMinor),
                    CommissionMinor = g.Sum(x => x.CommissionMinor),
                    DriverNetMinor = g.Sum(x => x.DriverNetMinor),
                    NetTotalMinor = g.Sum(x => x.DriverNetMinor + x.TipMinor),
                    LegacyTrips = g.Count(x => x.IsLegacy),
                })
                .ToList();

            return Results.Ok(new DriverDailyEarningsDto(driverId, currency, from, to, byDay));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    // Contract §c.4: per-trip earnings history. Same isolation as the
    // aggregates (COMPLETED + assigned driver only, Trip-owned rows only),
    // keyset pagination identical in scheme to the rider history
    // (RiderProductEndpoints): (completed_at DESC, trip_id DESC) with an
    // opaque cursor, limit 1..100 default 20.
    private static async Task<IResult> HandleTripsAsync(
        HttpContext http, TripDbContext db, CancellationToken ct,
        int? limit = null, string? cursor = null)
    {
        var driverId = RuntimeAuthentication.Subject(http.User);
        if (string.IsNullOrWhiteSpace(driverId))
            return Unauthorized(http);

        var pageSize = limit ?? DefaultTripsLimit;
        if (pageSize is < 1 or > MaxTripsLimit)
            return Results.BadRequest(new ErrorEnvelope(
                ErrorCodes.ValidationFailed,
                $"limit must be between 1 and {MaxTripsLimit}.",
                RetryDirectives.DoNotRetry,
                null,
                http.TraceIdentifier));

        DateTime? cursorAt = null;
        Guid? cursorId = null;
        if (!string.IsNullOrWhiteSpace(cursor))
        {
            if (!TryDecodeCursor(cursor, out var at, out var id))
                return Results.BadRequest(new ErrorEnvelope(
                    ErrorCodes.ValidationFailed,
                    "cursor is invalid.",
                    RetryDirectives.DoNotRetry,
                    null,
                    http.TraceIdentifier));
            cursorAt = at;
            cursorId = id;
        }

        try
        {
            // Legacy terminal rows may have a null completed_at; the sort key
            // falls back to updated_at exactly like the aggregate window.
            List<TripRecord> rows;
            if (cursorAt is { } afterAt && cursorId is { } afterId)
            {
                rows = await db.Trips.FromSqlInterpolated($"""
                    SELECT * FROM trips
                    WHERE assigned_driver_id = {driverId} AND state = 'COMPLETED'
                      AND (COALESCE(completed_at, updated_at) < {afterAt}
                        OR (COALESCE(completed_at, updated_at) = {afterAt} AND trip_id < {afterId}))
                    ORDER BY COALESCE(completed_at, updated_at) DESC, trip_id DESC
                    LIMIT {pageSize + 1}
                    """).AsNoTracking().ToListAsync(ct);
            }
            else
            {
                rows = await db.Trips.FromSqlInterpolated($"""
                    SELECT * FROM trips
                    WHERE assigned_driver_id = {driverId} AND state = 'COMPLETED'
                    ORDER BY COALESCE(completed_at, updated_at) DESC, trip_id DESC
                    LIMIT {pageSize + 1}
                    """).AsNoTracking().ToListAsync(ct);
            }

            var hasMore = rows.Count > pageSize;
            if (hasMore) rows = rows.Take(pageSize).ToList();

            var tripIds = rows.Select(x => x.TripId).ToList();
            var tips = tripIds.Count == 0
                ? new Dictionary<Guid, long>()
                : await db.Ratings.AsNoTracking()
                    .Where(x => tripIds.Contains(x.TripId))
                    .ToDictionaryAsync(x => x.TripId, x => x.TipMinor, ct);

            var sagas = tripIds.Count == 0
                ? new List<TripSaga>()
                : await db.Sagas.AsNoTracking()
                    .Where(x => tripIds.Contains(x.TripId))
                    .ToListAsync(ct);

            var cashConfirmed = tripIds.Count == 0
                ? new HashSet<Guid>()
                : (await db.CurrentCashCollections()
                    .Where(x => tripIds.Contains(x.TripId))
                    .Select(x => x.TripId)
                    .ToListAsync(ct)).ToHashSet();

            var items = new List<DriverEarningsTripDto>(rows.Count);
            foreach (var row in rows)
            {
                var isCash = string.Equals(row.PaymentMethod, "CASH", StringComparison.Ordinal);
                var confirmed = isCash && cashConfirmed.Contains(row.TripId);
                var tip = tips.GetValueOrDefault(row.TripId);
                var currentSaga = sagas.SingleOrDefault(x =>
                    x.TripId == row.TripId && x.MatchingRound == row.MatchingRound);
                items.Add(new DriverEarningsTripDto(
                    row.TripId,
                    DateTime.SpecifyKind(row.CompletedAt ?? row.UpdatedAt, DateTimeKind.Utc),
                    row.ServiceTier,
                    row.PaymentMethod,
                    row.FareAmountMinor ?? 0,
                    row.FareTaxMinor ?? 0,
                    row.FareCommissionMinor ?? 0,
                    DriverNet(row.FareDriverNetMinor, row.FareAmountMinor, IsLegacyPriceVersion(row.FarePriceVersion)),
                    tip,
                    tip == 0 ? RiderProductEndpoints.TipStatusNone :
                        isCash ? RiderProductEndpoints.TipStatusOutOfBand :
                        RiderProductEndpoints.TipStatusRecordedNotCollected,
                    TruthfulPaymentStatus(row, currentSaga, confirmed),
                    confirmed,
                    row.FarePriceVersion ?? string.Empty,
                    row.FareCurrency ?? "VND")
                {
                    ReviewRequired = currentSaga is not null && currentSaga.Status == "REQUIRES_REVIEW",
                    OnlinePaid = row.OnlinePaidAt is not null,
                    OnlinePaidAt = row.OnlinePaidAt,
                });
            }

            string? next = null;
            if (hasMore && rows.Count > 0)
            {
                var last = rows[^1];
                next = EncodeCursor(last.CompletedAt ?? last.UpdatedAt, last.TripId);
            }
            return Results.Ok(new DriverEarningsTripsPageDto(items, next));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
        }
    }

    // Cash follows the current attestation. Online-paid is the highest
    // precedence state; simulated methods otherwise follow the current saga.
    private static string TruthfulPaymentStatus(TripRecord row, TripSaga? currentSaga, bool cashConfirmed)
    {
        if (row.OnlinePaidAt is not null)
            return RiderProductEndpoints.PaymentStatusOnlinePaid;
        if (string.Equals(row.PaymentMethod, "CASH", StringComparison.Ordinal))
            return cashConfirmed
                ? RiderProductEndpoints.PaymentStatusCashCollected
                : RiderProductEndpoints.PaymentStatusCashPendingCollection;
        if (currentSaga is not null && currentSaga.Status == "REQUIRES_REVIEW")
            return "REQUIRES_REVIEW";
        if (currentSaga?.CaptureResolved == true)
            return "CAPTURED";
        if (currentSaga?.CaptureKey is not null)
            return "CAPTURE_PENDING";
        return row.IsPaymentAuthorized ? "AUTHORIZED" : "NOT_AUTHORIZED";
    }

    // Opaque cursor scheme shared with the rider history: base64url of
    // "{ticks:D}|{tripId:D}" (same encoding, keyed on completed_at here).
    private static string EncodeCursor(DateTime completedAtUtc, Guid tripId)
    {
        var raw = $"{completedAtUtc.Ticks:D}|{tripId:D}";
        return Convert.ToBase64String(Encoding.UTF8.GetBytes(raw))
            .TrimEnd('=').Replace('+', '-').Replace('/', '_');
    }

    private static bool TryDecodeCursor(string cursor, out DateTime completedAtUtc, out Guid tripId)
    {
        completedAtUtc = default;
        tripId = default;
        try
        {
            var padded = cursor.Replace('-', '+').Replace('_', '/');
            padded += new string('=', (4 - padded.Length % 4) % 4);
            var raw = Encoding.UTF8.GetString(Convert.FromBase64String(padded));
            var parts = raw.Split('|');
            if (parts.Length != 2 ||
                !long.TryParse(parts[0], out var ticks) ||
                ticks < DateTime.MinValue.Ticks || ticks > DateTime.MaxValue.Ticks ||
                !Guid.TryParse(parts[1], out tripId))
                return false;
            completedAtUtc = new DateTime(ticks, DateTimeKind.Utc);
            return true;
        }
        catch (FormatException)
        {
            return false;
        }
    }

    private static async Task<List<EarningRow>> LoadAsync(
        TripDbContext db, string driverId, DateTime from, DateTime to, CancellationToken ct)
    {
        var trips = await db.Trips.AsNoTracking()
            .Where(x => x.AssignedDriverId == driverId && x.State == "COMPLETED" &&
                (x.CompletedAt ?? x.UpdatedAt) >= from && (x.CompletedAt ?? x.UpdatedAt) < to)
            .Select(x => new
            {
                x.TripId,
                x.ServiceTier,
                x.FareCurrency,
                x.FarePriceVersion,
                x.FareAmountMinor,
                x.FareTaxMinor,
                x.FareCommissionMinor,
                x.FareDriverNetMinor,
                x.IsPaymentAuthorized,
                x.PaymentMethod,
                x.MatchingRound,
                x.OnlinePaidAt,
                OccurredAt = x.CompletedAt ?? x.UpdatedAt,
            })
            .ToListAsync(ct);

        var tripIds = trips.Select(x => x.TripId).ToList();
        var tips = tripIds.Count == 0
            ? new Dictionary<Guid, long>()
            : await db.Ratings.AsNoTracking()
                .Where(x => tripIds.Contains(x.TripId))
                .ToDictionaryAsync(x => x.TripId, x => x.TipMinor, ct);

        // A superseded round's capture does not apply to the replacement assignment.
        var capturedRounds = tripIds.Count == 0
            ? new HashSet<(Guid, int)>()
            : (await db.Sagas.AsNoTracking()
                .Where(x => tripIds.Contains(x.TripId) && x.CaptureResolved)
                .Select(x => new { x.TripId, x.MatchingRound })
                .ToListAsync(ct))
                .Select(x => (x.TripId, x.MatchingRound))
                .ToHashSet();

        // Only driver attestations count as cash collection.
        var cashConfirmed = tripIds.Count == 0
            ? new HashSet<Guid>()
            : (await db.CurrentCashCollections()
                .Where(x => tripIds.Contains(x.TripId))
                .Select(x => x.TripId)
                .ToListAsync(ct)).ToHashSet();

        return trips.Select(x =>
        {
            var isLegacy = IsLegacyPriceVersion(x.FarePriceVersion);
            return new EarningRow(
                x.TripId,
                x.ServiceTier,
                x.FareCurrency ?? "VND",
                x.FareAmountMinor ?? 0,
                x.IsPaymentAuthorized,
                IsCaptured(x.PaymentMethod, x.TripId, x.MatchingRound, capturedRounds, cashConfirmed,
                    x.OnlinePaidAt is not null),
                DateTime.SpecifyKind(x.OccurredAt, DateTimeKind.Utc),
                tips.GetValueOrDefault(x.TripId),
                x.FareTaxMinor ?? 0,
                x.FareCommissionMinor ?? 0,
                DriverNet(x.FareDriverNetMinor, x.FareAmountMinor, isLegacy),
                isLegacy,
                x.OnlinePaidAt is not null);
        }).ToList();
    }

    private static bool IsLegacyPriceVersion(string? version) =>
        version is P0FarePolicy.PriceVersion or P0FarePolicy.CarPriceVersion or P0FarePolicy.LargeCarPriceVersion;

    private static long DriverNet(long? frozenNet, long? fare, bool isLegacy) =>
        (isLegacy ? fare : frozenNet ?? fare) ?? 0;

    // Truthful captured derivation shared by every earnings surface: an
    // online-paid sandbox session is a collected payment; CASH is captured iff
    // a driver attestation exists; CARD/WALLET iff the current round's saga
    // capture resolved.
    private static bool IsCaptured(
        string? paymentMethod, Guid tripId, int matchingRound,
        HashSet<(Guid, int)> capturedRounds, HashSet<Guid> cashConfirmed, bool onlinePaid) =>
        onlinePaid ||
        (string.Equals(paymentMethod, "CASH", StringComparison.Ordinal)
            ? cashConfirmed.Contains(tripId)
            : capturedRounds.Contains((tripId, matchingRound)));

    private static bool TryWindow(
        HttpContext http, int? days, out DateTime from, out DateTime to, out IResult? error)
    {
        error = null;
        var window = days ?? DefaultDays;
        if (window is < 1 or > MaxDays)
        {
            from = to = default;
            error = Results.BadRequest(new ErrorEnvelope(
                ErrorCodes.ValidationFailed,
                $"days must be between 1 and {MaxDays}.",
                RetryDirectives.DoNotRetry,
                null,
                http.TraceIdentifier));
            return false;
        }

        to = DateTime.UtcNow.Date.AddDays(1);
        from = to.AddDays(-window);
        return true;
    }

    private static bool IsUnavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is Npgsql.NpgsqlException or DbUpdateException or InvalidOperationException or
         TimeoutException);

    private static IResult Unauthorized(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.Unauthenticated,
            "Authentication is required.",
            RetryDirectives.ReauthOrUserAction,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status401Unauthorized);

    private static IResult InfrastructureFailure(HttpContext http) =>
        Results.Json(new ErrorEnvelope(
            ErrorCodes.InfrastructureError,
            "The operation could not be completed.",
            RetryDirectives.RetrySameCommand,
            null,
            http.TraceIdentifier), statusCode: StatusCodes.Status500InternalServerError);
}
