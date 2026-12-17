using System.Globalization;
using System.Net;
using System.Text;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// Internal mock PSP (sandbox) for the course demo. Trip owns the whole flow:
// a Rider starts a checkout session, an anonymous mobile-friendly HTML page
// posts a server-signed HMAC form, and the webhook writes the durable
// online_paid_at fact on the Trip. No third-party merchant account exists and
// no Payment service is invented. Every route is inert unless
// Payment:Sandbox:Enabled is true.
public static class SandboxPaymentEndpoints
{
    public const string SandboxDisabled = "SANDBOX_DISABLED";
    public const string InvalidSignature = "INVALID_SIGNATURE";
    public const string StaleSignature = "STALE_SIGNATURE";

    // Same response shape for POST start and GET latest (plus paidAt), so the
    // Rider client renders one checkout model.
    public sealed record SandboxPaymentSessionDto(
        Guid? SessionId,
        string Status,
        long? AmountMinor,
        string? Currency,
        DateTime? ExpiresAt,
        DateTime? PaidAt,
        string? CheckoutUrl);

    public static void MapSandboxPaymentEndpoints(this WebApplication app)
    {
        app.MapPost("/rides/{tripId:guid}/sandbox-payment", StartAsync)
            .RequireAuthorization("Rider");
        app.MapGet("/rides/{tripId:guid}/sandbox-payment", StatusAsync)
            .RequireAuthorization("Rider");
        app.MapGet("/sandbox/checkout/{sessionId:guid}", CheckoutAsync).AllowAnonymous();
        app.MapPost("/sandbox/ipn", IpnAsync).AllowAnonymous();
        app.MapPost("/sandbox/checkout/{sessionId:guid}/cancel", CancelAsync).AllowAnonymous();
    }

    // Both cash endpoints and the IPN take the Trip row lock before deciding
    // who settled the fare. Include the older collection fact before backfill.
    private static async Task<bool> CanPayAsync(TripDbContext db, TripRecord? row, CancellationToken ct) =>
        row is not null && SandboxPaymentPolicy.IsPayableState(row.State) &&
        row.CashCollectedAt is null && row.OnlinePaidAt is null &&
        !await db.CurrentCashCollections().AnyAsync(x => x.TripId == row.TripId, ct);

    private static async Task<IResult> StartAsync(
        Guid tripId, HttpContext http, TripDbContext db, SandboxPaymentOptions options,
        CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Error(http, 401, ErrorCodes.Unauthenticated, RetryDirectives.ReauthOrUserAction);
        if (!options.Enabled)
            return Error(http, 409, SandboxDisabled, RetryDirectives.DoNotRetry);

        try
        {
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var row = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {tripId} FOR UPDATE").ToListAsync(ct))
                .SingleOrDefault();

            var decision = SandboxPaymentPolicy.DecideStart(
                options.Enabled,
                row is not null,
                row is not null && string.Equals(row.RiderId, riderId, StringComparison.Ordinal),
                row?.State);
            switch (decision)
            {
                case SandboxStartDecision.Disabled:
                    return Error(http, 409, SandboxDisabled, RetryDirectives.DoNotRetry);
                case SandboxStartDecision.NotFound:
                    return Error(http, 404, ErrorCodes.ActiveTripNotFound, RetryDirectives.DoNotRetry);
                case SandboxStartDecision.PaymentNotApplicable:
                    return Error(http, 409, SandboxPaymentPolicy.PaymentNotApplicable,
                        RetryDirectives.DoNotRetry, tripId);
            }

            if (row!.FareAmountMinor is not { } amount ||
                string.IsNullOrWhiteSpace(row.FareCurrency) ||
                row.FareCurrency.Length > 3)
            {
                return Error(http, 409, SandboxPaymentPolicy.PaymentNotApplicable,
                    RetryDirectives.DoNotRetry, tripId);
            }

            // A Trip that already has an online-payment session is never
            // charged twice: the original (paid) session is returned.
            if (row.OnlinePaymentSessionId is { } paidSessionId)
            {
                var paid = await db.SandboxPaymentSessions.AsNoTracking()
                    .SingleOrDefaultAsync(x => x.SessionId == paidSessionId, ct);
                if (paid is not null)
                {
                    await tx.CommitAsync(ct);
                    return Results.Ok(ToDto(paid, BuildCheckoutUrl(http, options, paid.SessionId)));
                }
            }

            if (!await CanPayAsync(db, row, ct))
                return Error(http, 409, SandboxPaymentPolicy.PaymentNotApplicable,
                    RetryDirectives.DoNotRetry, tripId);

            var now = DateTime.UtcNow;
            var open = await db.SandboxPaymentSessions
                .Where(x => x.TripId == tripId && x.Status == SandboxPaymentStatus.Pending)
                .OrderByDescending(x => x.CreatedAt)
                .ThenByDescending(x => x.SessionId)
                .FirstOrDefaultAsync(ct);
            if (open is not null)
            {
                if (!open.ExpireIfNeeded(now))
                {
                    await tx.CommitAsync(ct);
                    return Results.Ok(ToDto(open, BuildCheckoutUrl(http, options, open.SessionId)));
                }

                // Expired sessions leave the partial unique slot so a fresh
                // checkout can replace them without deleting history.
                await db.SaveChangesAsync(ct);
            }

            var session = SandboxPaymentSession.Create(
                Guid.NewGuid(), tripId, row.RiderId, amount, row.FareCurrency,
                now, SandboxPaymentPolicy.SessionLifetime);
            db.SandboxPaymentSessions.Add(session);
            await db.SaveChangesAsync(ct);
            await tx.CommitAsync(ct);
            return Results.Ok(ToDto(session, BuildCheckoutUrl(http, options, session.SessionId)));
        }
        catch (DbUpdateException ex) when (IsPendingSessionConflict(ex))
        {
            // A concurrent start won the one-PENDING-per-Trip index. The unique
            // check waits for its commit, so the winner is readable now.
            db.ChangeTracker.Clear();
            var existing = await db.SandboxPaymentSessions.AsNoTracking()
                .Where(x => x.TripId == tripId && x.Status == SandboxPaymentStatus.Pending)
                .OrderByDescending(x => x.CreatedAt)
                .ThenByDescending(x => x.SessionId)
                .FirstOrDefaultAsync(ct);
            return existing is null
                ? Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId)
                : Results.Ok(ToDto(existing, BuildCheckoutUrl(http, options, existing.SessionId)));
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    private static async Task<IResult> StatusAsync(
        Guid tripId, HttpContext http, TripDbContext db, SandboxPaymentOptions options,
        CancellationToken ct)
    {
        if (!RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            return Error(http, 401, ErrorCodes.Unauthenticated, RetryDirectives.ReauthOrUserAction);
        if (!options.Enabled)
            return Error(http, 409, SandboxDisabled, RetryDirectives.DoNotRetry);

        try
        {
            var row = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            if (row is null || !string.Equals(row.RiderId, riderId, StringComparison.Ordinal))
                return Error(http, 404, ErrorCodes.ActiveTripNotFound, RetryDirectives.DoNotRetry);

            var session = await db.SandboxPaymentSessions.AsNoTracking()
                .Where(x => x.TripId == tripId)
                .OrderByDescending(x => x.CreatedAt)
                .ThenByDescending(x => x.SessionId)
                .FirstOrDefaultAsync(ct);
            if (session is null)
            {
                return Results.Ok(new SandboxPaymentSessionDto(
                    null, SandboxPaymentStatus.None, null, null, null, null, null));
            }

            var status = SandboxPaymentPolicy.EffectiveStatus(
                session.Status, session.ExpiresAt, DateTime.UtcNow);
            if (status == SandboxPaymentStatus.Pending && !await CanPayAsync(db, row, ct))
                status = SandboxPaymentStatus.Cancelled;
            return Results.Ok(ToDto(session,
                BuildCheckoutUrl(http, options, session.SessionId), status));
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Error(http, 503, "UNKNOWN_OUTCOME", RetryDirectives.ReconcileExisting, tripId);
        }
    }

    // Anonymous, mobile-first checkout page. Everything is an inline string:
    // no Razor, no external CSS/fonts/assets. Both forms carry a valid HMAC
    // signature generated at render time, so a forged POST cannot be made by
    // editing the visible fields.
    private static async Task<IResult> CheckoutAsync(
        Guid sessionId, HttpContext http, TripDbContext db, SandboxPaymentOptions options,
        CancellationToken ct)
    {
        if (!options.Enabled || string.IsNullOrWhiteSpace(options.Secret))
            return Page(ClosedPage("Cổng thanh toán giả lập hiện không khả dụng."), 404);

        try
        {
            var session = await db.SandboxPaymentSessions.AsNoTracking()
                .SingleOrDefaultAsync(x => x.SessionId == sessionId, ct);
            if (session is null)
                return Page(ClosedPage("Không tìm thấy phiên thanh toán."), 404);

            var now = DateTime.UtcNow;
            var status = SandboxPaymentPolicy.EffectiveStatus(
                session.Status, session.ExpiresAt, now);
            if (status == SandboxPaymentStatus.Pending)
            {
                var trip = await db.Trips.AsNoTracking()
                    .SingleOrDefaultAsync(x => x.TripId == session.TripId, ct);
                if (!await CanPayAsync(db, trip, ct))
                    return Page(ClosedPage("Chuyến đi này không còn cần thanh toán."));
            }
            return status switch
            {
                SandboxPaymentStatus.Paid => Page(PaidPage(session)),
                SandboxPaymentStatus.Cancelled => Page(CancelledPage()),
                SandboxPaymentStatus.Expired => Page(ExpiredPage()),
                _ => Page(BuildCheckoutPage(session, options.Secret, now)),
            };
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Page(ClosedPage("Không thể tải cổng thanh toán. Vui lòng thử lại."), 503);
        }
    }

    // Signed sandbox IPN. PAID is idempotent and atomically writes the session
    // and the Trip online-paid fact; CANCELLED only closes the session.
    private static async Task<IResult> IpnAsync(
        HttpContext http, TripDbContext db, SandboxPaymentOptions options, CancellationToken ct)
    {
        if (!options.Enabled)
            return Error(http, 404, SandboxDisabled, RetryDirectives.DoNotRetry);
        if (!http.Request.HasFormContentType)
            return InvalidSignatureResult(http);

        IFormCollection form;
        try
        {
            form = await http.Request.ReadFormAsync(ct);
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException)
        {
            return InvalidSignatureResult(http);
        }

        var sessionIdText = form["sessionId"].FirstOrDefault();
        var outcome = form["outcome"].FirstOrDefault()?.Trim();
        var issuedAt = form["issuedAt"].FirstOrDefault()?.Trim();
        var signature = form["signature"].FirstOrDefault();
        if (!Guid.TryParse(sessionIdText, out var sessionId) ||
            string.IsNullOrWhiteSpace(outcome) ||
            string.IsNullOrWhiteSpace(issuedAt) ||
            string.IsNullOrWhiteSpace(signature))
        {
            return InvalidSignatureResult(http);
        }

        if (!SandboxPaymentSignature.Verify(options.Secret, sessionId, outcome, issuedAt, signature))
            return InvalidSignatureResult(http);

        if (!DateTimeOffset.TryParse(issuedAt, CultureInfo.InvariantCulture,
                DateTimeStyles.RoundtripKind, out var issued))
        {
            return InvalidSignatureResult(http);
        }

        var now = DateTime.UtcNow;
        if (now - issued.UtcDateTime > SandboxPaymentPolicy.SignatureMaxAge)
            return StaleSignatureResult(http);

        var normalizedOutcome = outcome.ToUpperInvariant();
        if (normalizedOutcome is not (SandboxPaymentStatus.Paid or SandboxPaymentStatus.Cancelled))
            return InvalidSignatureResult(http);

        try
        {
            await using var tx = await db.Database.BeginTransactionAsync(ct);

            // Lock order is Trip -> session, matching StartAsync (which locks
            // the Trip first). This avoids a deadlock between an expiring open
            // session and an in-flight IPN for the same Trip.
            var sessionTripId = await db.SandboxPaymentSessions.AsNoTracking()
                .Where(x => x.SessionId == sessionId)
                .Select(x => (Guid?)x.TripId)
                .SingleOrDefaultAsync(ct);
            if (sessionTripId is null)
                return Page(ClosedPage("Không tìm thấy phiên thanh toán."), 404);

            var tripRow = (await db.Trips.FromSqlInterpolated(
                $"SELECT * FROM trips WHERE trip_id = {sessionTripId} FOR UPDATE")
                .ToListAsync(ct)).SingleOrDefault();
            var session = (await db.SandboxPaymentSessions.FromSqlInterpolated(
                $"SELECT * FROM sandbox_payment_sessions WHERE session_id = {sessionId} FOR UPDATE")
                .ToListAsync(ct)).SingleOrDefault();
            if (session is null || session.TripId != sessionTripId)
                return Page(ClosedPage("Không tìm thấy phiên thanh toán."), 404);

            session.ExpireIfNeeded(now);

            if (normalizedOutcome == SandboxPaymentStatus.Cancelled)
            {
                if (session.Status == SandboxPaymentStatus.Pending)
                {
                    session.MarkCancelled();
                    await db.SaveChangesAsync(ct);
                }

                await tx.CommitAsync(ct);
                return Page(session.Status switch
                {
                    SandboxPaymentStatus.Paid => PaidPage(session),
                    SandboxPaymentStatus.Expired => ExpiredPage(),
                    _ => CancelledPage(),
                });
            }

            // PAID replay: same page, never a rewritten timestamp.
            if (session.Status == SandboxPaymentStatus.Paid)
            {
                await tx.CommitAsync(ct);
                return Page(PaidPage(session));
            }

            if (session.Status != SandboxPaymentStatus.Pending)
            {
                await tx.CommitAsync(ct);
                return Page(session.Status == SandboxPaymentStatus.Cancelled
                    ? CancelledPage()
                    : ExpiredPage());
            }

            if (tripRow is null || !await CanPayAsync(db, tripRow, ct))
            {
                session.MarkCancelled();
                await db.SaveChangesAsync(ct);
                await tx.CommitAsync(ct);
                return Page(ClosedPage("Chuyến đi này không còn cần thanh toán."));
            }

            var paidAt = SandboxPaymentPolicy.TruncateToMicrosecond(now);
            session.MarkPaid(paidAt);
            var trip = TripMapper.ToDomain(tripRow);
            trip.MarkOnlinePaid(session.SessionId, paidAt);
            // The same SaveChanges commits the session row and the Trip column:
            // no window where one is money-paid and the other is not.
            await new TripRepository(db).SaveAsync(trip, ct);
            await tx.CommitAsync(ct);
            return Page(PaidPage(session));
        }
        catch (TripDataException)
        {
            return Page(ClosedPage("Không thể ghi nhận thanh toán cho chuyến đi này."), 503);
        }
        catch (InvalidOperationException)
        {
            return Page(ClosedPage("Chuyến đi không còn hợp lệ để thanh toán."));
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Page(ClosedPage("Không thể xử lý thanh toán. Vui lòng thử lại."), 503);
        }
    }

    // Cancellation is not a payment, so it needs no signature. A PAID session
    // is never downgraded.
    private static async Task<IResult> CancelAsync(
        Guid sessionId, HttpContext http, TripDbContext db, SandboxPaymentOptions options,
        CancellationToken ct)
    {
        if (!options.Enabled)
            return Page(ClosedPage("Cổng thanh toán giả lập hiện không khả dụng."), 404);

        try
        {
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var session = (await db.SandboxPaymentSessions.FromSqlInterpolated(
                $"SELECT * FROM sandbox_payment_sessions WHERE session_id = {sessionId} FOR UPDATE")
                .ToListAsync(ct)).SingleOrDefault();
            if (session is null)
                return Page(ClosedPage("Không tìm thấy phiên thanh toán."), 404);

            session.ExpireIfNeeded(DateTime.UtcNow);
            if (session.Status == SandboxPaymentStatus.Pending)
            {
                session.MarkCancelled();
                await db.SaveChangesAsync(ct);
            }

            await tx.CommitAsync(ct);
            return Page(session.Status switch
            {
                SandboxPaymentStatus.Paid => PaidPage(session),
                SandboxPaymentStatus.Expired => ExpiredPage(),
                _ => CancelledPage(),
            });
        }
        catch (Exception ex) when (Unavailable(ex, ct))
        {
            return Page(ClosedPage("Không thể huỷ phiên thanh toán. Vui lòng thử lại."), 503);
        }
    }

    private static string BuildCheckoutUrl(
        HttpContext http, SandboxPaymentOptions options, Guid sessionId)
    {
        var baseUrl = options.PublicBaseUrl;
        if (string.IsNullOrWhiteSpace(baseUrl))
            baseUrl = $"{http.Request.Scheme}://{http.Request.Host}";
        return $"{baseUrl.TrimEnd('/')}/sandbox/checkout/{sessionId:D}";
    }

    private static SandboxPaymentSessionDto ToDto(
        SandboxPaymentSession session, string checkoutUrl, string? status = null) => new(
        session.SessionId,
        status ?? session.Status,
        session.AmountMinor,
        session.Currency,
        session.ExpiresAt,
        session.PaidAt,
        checkoutUrl);

    private static string BuildCheckoutPage(
        SandboxPaymentSession session, string secret, DateTime nowUtc)
    {
        var issuedAt = SandboxPaymentPolicy.FormatIssuedAt(nowUtc);
        var paySignature = SandboxPaymentSignature.Sign(
            secret, session.SessionId, SandboxPaymentStatus.Paid, issuedAt);
        var cancelSignature = SandboxPaymentSignature.Sign(
            secret, session.SessionId, SandboxPaymentStatus.Cancelled, issuedAt);
        var cancelAction = $"/sandbox/checkout/{session.SessionId:D}/cancel";

        return Layout("Cổng thanh toán giả lập", $$"""
            <span class="badge">Cổng thanh toán giả lập — Sandbox nội bộ, không phải giao dịch thật</span>
            <h1>Thanh toán chuyến đi</h1>
            <p class="amount">{{Money(session.AmountMinor, session.Currency)}}</p>
            <p class="meta">
              Mã chuyến: <strong>{{ShortRef(session.TripId)}}</strong><br>
              Phiên: {{session.SessionId:D}}<br>
              Hết hạn: {{FormatTime(session.ExpiresAt)}}
            </p>
            <form method="post" action="/sandbox/ipn">
              <input type="hidden" name="sessionId" value="{{session.SessionId:D}}">
              <input type="hidden" name="outcome" value="PAID">
              <input type="hidden" name="issuedAt" value="{{Html(issuedAt)}}">
              <input type="hidden" name="signature" value="{{paySignature}}">
              <button class="pay" type="submit">Thanh toán thử</button>
            </form>
            <form method="post" action="{{cancelAction}}">
              <input type="hidden" name="sessionId" value="{{session.SessionId:D}}">
              <input type="hidden" name="outcome" value="CANCELLED">
              <input type="hidden" name="issuedAt" value="{{Html(issuedAt)}}">
              <input type="hidden" name="signature" value="{{cancelSignature}}">
              <button class="cancel" type="submit">Huỷ</button>
            </form>
            """);
    }

    private static string PaidPage(SandboxPaymentSession session) =>
        Layout("Thanh toán thành công", $$"""
            <span class="badge">Cổng thanh toán giả lập — Sandbox nội bộ, không phải giao dịch thật</span>
            <h1>Thanh toán thành công</h1>
            <p class="amount">{{Money(session.AmountMinor, session.Currency)}}</p>
            <p class="meta">Chuyến đi <strong>{{ShortRef(session.TripId)}}</strong> đã được ghi nhận thanh toán online.</p>
            <a class="return" href="toi://payment/return?tripId={{session.TripId:D}}">Quay lại ứng dụng</a>
            """);

    private static string CancelledPage() =>
        Layout("Đã huỷ thanh toán", """
            <h1>Đã huỷ thanh toán</h1>
            <p class="notice">Phiên thanh toán đã được huỷ. Không có khoản tiền nào bị trừ.</p>
            """);

    private static string ExpiredPage() =>
        Layout("Phiên thanh toán đã hết hạn", """
            <h1>Phiên thanh toán đã hết hạn</h1>
            <p class="notice">Phiên thanh toán đã đóng. Vui lòng tạo phiên mới trong ứng dụng.</p>
            """);

    private static string ClosedPage(string message) =>
        Layout("Cổng thanh toán đã đóng", $"""
            <h1>Cổng thanh toán đã đóng</h1>
            <p class="notice">{Html(message)}</p>
            """);

    private static string Layout(string title, string body) => $$"""
        <!doctype html>
        <html lang="vi">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>{{Html(title)}}</title>
        <style>
        :root { color-scheme: light; }
        * { box-sizing: border-box; }
        body { margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
          padding: 16px; background: #f2f4f7; color: #101828;
          font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif; }
        .card { width: 100%; max-width: 420px; background: #fff; border-radius: 16px; padding: 24px;
          box-shadow: 0 10px 30px rgba(16, 24, 40, .12); }
        .badge { display: block; background: #fff7ed; border: 1px solid #fed7aa; color: #9a3412;
          border-radius: 10px; padding: 10px 12px; font-size: 13px; font-weight: 600;
          line-height: 1.45; margin-bottom: 20px; }
        h1 { font-size: 22px; margin: 0 0 12px; }
        .amount { font-size: 34px; font-weight: 800; margin: 16px 0; letter-spacing: -.5px; }
        .meta { color: #475467; font-size: 14px; line-height: 1.6; }
        .meta strong { color: #101828; }
        button { width: 100%; border: 0; border-radius: 12px; padding: 16px; font-size: 17px;
          font-weight: 700; cursor: pointer; margin-top: 12px; }
        .pay { background: #0b7a3b; color: #fff; }
        .cancel { background: #f2f4f7; color: #344054; }
        a.return { display: block; text-align: center; background: #0b7a3b; color: #fff;
          text-decoration: none; border-radius: 12px; padding: 16px; font-size: 17px;
          font-weight: 700; margin-top: 16px; }
        .notice { border-radius: 12px; padding: 16px; background: #f9fafb;
          border: 1px solid #eaecf0; line-height: 1.55; }
        </style>
        </head>
        <body>
        <main class="card">
        {{body}}
        </main>
        </body>
        </html>
        """;

    private static string Money(long amountMinor, string currency) =>
        $"{amountMinor.ToString("N0", CultureInfo.InvariantCulture)} {WebUtility.HtmlEncode(currency)}";

    private static string ShortRef(Guid tripId) => tripId.ToString("N")[..8];

    private static string FormatTime(DateTime utc) =>
        Html(DateTime.SpecifyKind(utc, DateTimeKind.Utc)
            .AddHours(7)
            .ToString("HH:mm 'giờ VN' (dd/MM)", CultureInfo.InvariantCulture));

    private static string Html(string value) => WebUtility.HtmlEncode(value);

    private static IResult Page(string html, int statusCode = StatusCodes.Status200OK) =>
        Results.Content(html, "text/html", Encoding.UTF8, statusCode);

    private static IResult InvalidSignatureResult(HttpContext http) =>
        Error(http, 400, InvalidSignature, RetryDirectives.DoNotRetry);

    private static IResult StaleSignatureResult(HttpContext http) =>
        Error(http, 400, StaleSignature, RetryDirectives.DoNotRetry);

    private static IResult Error(
        HttpContext http, int status, string code, string retry, Guid? resourceId = null) =>
        Results.Json(new ErrorEnvelope(
            code,
            code switch
            {
                SandboxDisabled => "The sandbox payment gateway is disabled.",
                ErrorCodes.ActiveTripNotFound => "The Trip does not exist for the Rider.",
                SandboxPaymentPolicy.PaymentNotApplicable => "This ride cannot be paid online.",
                InvalidSignature => "The sandbox signature is invalid.",
                StaleSignature => "The sandbox signature is stale.",
                _ => "The operation could not be completed.",
            },
            retry, resourceId, http.TraceIdentifier), statusCode: status);

    private static bool IsPendingSessionConflict(DbUpdateException ex) =>
        ex.InnerException is PostgresException
        {
            SqlState: PostgresErrorCodes.UniqueViolation,
            ConstraintName: "ux_sandbox_payment_sessions_trip_pending",
        };

    private static bool Unavailable(Exception ex, CancellationToken ct) =>
        !ct.IsCancellationRequested &&
        (ex is NpgsqlException or DbUpdateException or HttpRequestException or
            TaskCanceledException or System.Text.Json.JsonException or IOException or
            TimeoutException ||
            ex.InnerException is NpgsqlException);
}
