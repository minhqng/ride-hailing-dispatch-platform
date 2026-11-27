using Microsoft.EntityFrameworkCore;
using RideHailing.Security;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Driver earnings projection derived ONLY from Trip-owned rows:
//   - the Trip must be COMPLETED and assigned to the authenticated Driver;
//   - fare comes from the frozen FareSnapshot on that Trip;
//   - tip comes from the Trip-owned Rider rating;
//   - "captured" is reported from Trip's own Saga capture evidence.
// No Driver/Payment database is read and no commission model is invented.
// Cash/authorized/captured semantics remain downstream Payment truth; this is
// the Trip-side paid-ride projection documented in docs/TRIP-EARNINGS.md.
public static class DriverEarningsEndpoints
{
    private const int DefaultDays = 30;
    private const int MaxDays = 365;

    public static void MapDriverEarningsEndpoints(this WebApplication app)
    {
        app.MapGet("/driver/earnings/summary", HandleSummaryAsync).RequireAuthorization("Driver");
        app.MapGet("/driver/earnings/daily", HandleDailyAsync).RequireAuthorization("Driver");
    }

    public sealed record TierEarningsDto(
        string ServiceTier, int Trips, long GrossFareMinor, long TipsMinor, long TotalMinor)
    {
        public long TaxMinor { get; init; }
        public long CommissionMinor { get; init; }
        public long DriverNetMinor { get; init; }
        public long NetTotalMinor { get; init; }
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
    }

    public sealed record DriverDailyEarningsDto(
        string DriverId,
        string Currency,
        DateTime From,
        DateTime To,
        IReadOnlyList<DailyEarningsDto> Days);

    private sealed record EarningRow(
        Guid TripId, string ServiceTier, string Currency, long FareMinor,
        bool Authorized, bool Captured, DateTime OccurredAt, long TipMinor,
        long TaxMinor, long CommissionMinor, long DriverNetMinor);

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
                })
                .ToList();

            return Results.Ok(new DriverDailyEarningsDto(driverId, currency, from, to, byDay));
        }
        catch (Exception ex) when (IsUnavailable(ex, ct))
        {
            return InfrastructureFailure(http);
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
                x.FareAmountMinor,
                x.FareTaxMinor,
                x.FareCommissionMinor,
                x.FareDriverNetMinor,
                x.IsPaymentAuthorized,
                x.MatchingRound,
                OccurredAt = x.CompletedAt ?? x.UpdatedAt,
            })
            .ToListAsync(ct);

        var tripIds = trips.Select(x => x.TripId).ToList();
        var tips = tripIds.Count == 0
            ? new Dictionary<Guid, long>()
            : await db.Ratings.AsNoTracking()
                .Where(x => tripIds.Contains(x.TripId))
                .ToDictionaryAsync(x => x.TripId, x => x.TipMinor, ct);

        var captured = tripIds.Count == 0
            ? new HashSet<Guid>()
            : (await db.Sagas.AsNoTracking()
                .Where(x => tripIds.Contains(x.TripId) && x.CaptureResolved)
                .Select(x => x.TripId)
                .Distinct()
                .ToListAsync(ct)).ToHashSet();

        return trips.Select(x => new EarningRow(
            x.TripId,
            x.ServiceTier,
            x.FareCurrency ?? "VND",
            x.FareAmountMinor ?? 0,
            x.IsPaymentAuthorized,
            captured.Contains(x.TripId),
            DateTime.SpecifyKind(x.OccurredAt, DateTimeKind.Utc),
            tips.GetValueOrDefault(x.TripId),
            x.FareTaxMinor ?? 0,
            x.FareCommissionMinor ?? 0,
            x.FareDriverNetMinor is > 0 ? x.FareDriverNetMinor.Value : (x.FareAmountMinor ?? 0)))
            .ToList();
    }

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
