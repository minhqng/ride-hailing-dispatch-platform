using System.Buffers;
using Microsoft.AspNetCore.Http.Features;
using RideHailing.Security;

namespace Gateway;

public static class MobileAuthorityRoutes
{
    // SSE streams are long-lived. The upstream read is idle-bounded rather
    // than capped at the whole connection lifetime: Trip emits heartbeats, so
    // a healthy stream can stay open while a stalled one is closed.
    private static readonly TimeSpan DefaultEventStreamIdleTimeout = TimeSpan.FromMinutes(10);

    public static void MapMobileAuthorityRoutes(this WebApplication app)
    {
        // Identity owns /auth (login/register/refresh/logout/session). The
        // endpoints themselves enforce credentials; the public routes must not
        // be rejected by the gateway before Identity can answer. PATCH carries
        // the authenticated profile edit (docs/09 P1-2) and is still
        // authorized by Identity's own bearer requirement.
        foreach (var route in new[] { "/auth", "/auth/{**path}" })
            app.MapMethods(route, ["GET", "POST", "PATCH"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Identity", publicRoute: true));
        // Rider membership projection is Trip-owned.
        app.MapMethods("/membership/me", ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Rider"));
        // Rider home tier summary is Trip-owned and read-only.
        app.MapMethods("/pricing/tiers", ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Rider"));
        // Notification device registration is Notification-owned.
        foreach (var route in new[] { "/notifications", "/notifications/{**path}" })
            app.MapMethods(route, ["GET", "POST", "PUT", "DELETE"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Notification"));
        foreach (var route in new[] { "/rides", "/rides/{**path}" })
            app.MapMethods(route, ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip"));
        // Driver-owned Trip routes require an approved Driver; a pending
        // Driver token must never reach them even though its role is Driver.
        foreach (var route in new[] { "/driver/rides", "/driver/rides/{**path}", "/driver-offers/current" })
            app.MapMethods(route, ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Driver"));
        // Trip owns the Driver earnings projections, while the remaining
        // /driver surface belongs to Driver. Literal routes take precedence
        // over the catch-all below; mapping them first keeps the split clear.
        // /driver/earnings/trips (contract §c.4 per-trip history) is Trip-owned
        // too and must be listed here or the catch-all would send it to Driver.
        foreach (var route in new[] { "/driver/earnings/summary", "/driver/earnings/daily", "/driver/earnings/trips" })
            app.MapMethods(route, ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Driver"));
        // Driver rating chip is Trip-owned too: ratings live with the Trip
        // rows, so this literal route must precede the Driver catch-all.
        app.MapMethods("/driver/rating-summary", ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Driver"));
        app.MapMethods("/driver/{**path}", ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Driver", requiredRole: "Driver"));
        // Rider-only privacy-limited read model. Forwarded only when the
        // Matching authority URL is configured; the Matching service enforces
        // the same Rider policy again at its own edge.
        app.MapMethods("/nearby-drivers", ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Matching", requiredRole: "Rider"));
        // Fare preview is read-only but belongs to Trip; CreateRide remains the
        // only authority that freezes a fare. Rider policy matches the Trip
        // endpoint, and the fixed JSON body streams through unchanged.
        app.MapMethods("/quotes", ["POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", requiredRole: "Rider"));
        // Mock PSP (sandbox): the checkout page is opened in a browser tab and
        // the payment form posts back without a bearer token. Both routes are
        // public at the gateway; Trip still requires an unguessable session id
        // and an HMAC signature for the outcome, and is off unless configured.
        foreach (var route in new[] { "/sandbox", "/sandbox/{**path}" })
            app.MapMethods(route, ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip", publicRoute: true));
        // Explicit SSE routes take precedence over the /rides catch-alls above.
        // They must not use the fixed 10 s deadline or the whole-response copy:
        // each upstream chunk is forwarded and flushed as it arrives.
        app.MapGet("/rides/{tripId}/events", (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => StreamEventsAsync(h, clients, config, env, "Trip"));
        app.MapGet("/driver/rides/{tripId}/events", (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => StreamEventsAsync(h, clients, config, env, "Trip"));
    }

    private static async Task ForwardAsync(HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env, string service, string? requiredRole = null, bool publicRoute = false)
    {
        if (!publicRoute && !TryAuthorize(h, requiredRole, out var denied)) { await denied; return; }
        if (!TryResolveServiceAddress(config, env, service, out var address))
        { await ErrorAsync(h, 503, "DEPENDENCY_UNAVAILABLE", "RECONCILE_EXISTING"); return; }
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            var target = new Uri(address, h.Request.Path + h.Request.QueryString);
            var path = target.AbsolutePath;
            var allowed = service == "Identity" ? path == "/auth" || path.StartsWith("/auth/", StringComparison.Ordinal) :
                service == "Notification" ? path == "/notifications" || path.StartsWith("/notifications/", StringComparison.Ordinal) :
                service == "Driver" ? path.StartsWith("/driver/", StringComparison.Ordinal) :
                service == "Matching" ? path == "/nearby-drivers" :
                path == "/rides" || path.StartsWith("/rides/", StringComparison.Ordinal) ||
                path == "/sandbox" || path.StartsWith("/sandbox/", StringComparison.Ordinal) ||
                path == "/driver/rides" || path.StartsWith("/driver/rides/", StringComparison.Ordinal) ||
                path == "/driver-offers/current" || path == "/quotes" || path == "/membership/me" || path == "/pricing/tiers" ||
                path == "/driver/earnings/summary" || path == "/driver/earnings/daily" || path == "/driver/earnings/trips" ||
                path == "/driver/rating-summary";
            if (!allowed) { await ErrorAsync(h, 404, "NOT_FOUND", "DO_NOT_RETRY"); return; }
            using var request = new HttpRequestMessage(new HttpMethod(h.Request.Method), target);
            // Preserve the public Host. Downstream services build absolute links
            // (for example the mock PSP checkout URL) from the request host, and
            // the container name would otherwise leak into client-facing URLs.
            if (!string.IsNullOrEmpty(h.Request.Host.Value))
                request.Headers.Host = h.Request.Host.Value;
            if (h.Request.Method is "POST" or "PATCH")
            {
                request.Content = new StreamContent(h.Request.Body);
                if (h.Request.ContentType is { } type) request.Content.Headers.TryAddWithoutValidation("Content-Type", type);
            }
            foreach (var header in new[] { "Authorization", "Idempotency-Key", "X-Identity-Admin-Key", "X-Driver-Session-Epoch", "X-Driver-Session-Id", "traceparent", "tracestate", "X-Correlation-Id" })
                if (h.Request.Headers.TryGetValue(header, out var value)) request.Headers.TryAddWithoutValidation(header, value.ToArray());
            using var response = await clients.CreateClient("MobileProxy").SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            h.Response.StatusCode = (int)response.StatusCode;
            if (response.Content.Headers.ContentType is { } contentType) h.Response.ContentType = contentType.ToString();
            CopyResponseHeaders(h, response);
            await response.Content.CopyToAsync(h.Response.Body, deadline.Token);
        }
        catch (Exception ex) when (!h.RequestAborted.IsCancellationRequested && ex is HttpRequestException or OperationCanceledException or IOException)
        {
            if (h.Response.HasStarted) h.Abort();
            else await ErrorAsync(h, 503, "UNKNOWN_OUTCOME", "RECONCILE_EXISTING");
        }
    }

    private static async Task StreamEventsAsync(HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env, string service)
    {
        var requiredRole = h.Request.Path.StartsWithSegments("/driver", StringComparison.OrdinalIgnoreCase)
            ? "Driver"
            : null;
        if (!TryAuthorize(h, requiredRole, out var denied)) { await denied; return; }
        if (!TryResolveServiceAddress(config, env, service, out var address))
        { await ErrorAsync(h, 503, "DEPENDENCY_UNAVAILABLE", "RECONCILE_EXISTING"); return; }

        var target = new Uri(address, h.Request.Path + h.Request.QueryString);
        var path = target.AbsolutePath;
        var allowed = path.StartsWith("/rides/", StringComparison.Ordinal) && path.EndsWith("/events", StringComparison.Ordinal) ||
            path.StartsWith("/driver/rides/", StringComparison.Ordinal) && path.EndsWith("/events", StringComparison.Ordinal);
        if (!allowed) { await ErrorAsync(h, 404, "NOT_FOUND", "DO_NOT_RETRY"); return; }

        var idleTimeout = EventStreamIdleTimeout(config);
        using var request = new HttpRequestMessage(HttpMethod.Get, target);
        foreach (var header in new[] { "Authorization", "Last-Event-ID", "traceparent", "tracestate", "X-Correlation-Id" })
            if (h.Request.Headers.TryGetValue(header, out var value)) request.Headers.TryAddWithoutValidation(header, value.ToArray());
        if (!request.Headers.Contains("Accept")) request.Headers.TryAddWithoutValidation("Accept", "text/event-stream");

        try
        {
            using var headersDeadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted);
            headersDeadline.CancelAfter(idleTimeout);
            using var upstream = await clients.CreateClient("MobileStreamProxy")
                .SendAsync(request, HttpCompletionOption.ResponseHeadersRead, headersDeadline.Token);

            h.Response.StatusCode = (int)upstream.StatusCode;
            if (upstream.Content.Headers.ContentType is { } contentType) h.Response.ContentType = contentType.ToString();
            CopyResponseHeaders(h, upstream);

            var isEventStream = upstream.StatusCode == System.Net.HttpStatusCode.OK &&
                string.Equals(upstream.Content.Headers.ContentType?.MediaType, "text/event-stream", StringComparison.OrdinalIgnoreCase);
            if (!isEventStream)
            {
                using var errorDeadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted);
                errorDeadline.CancelAfter(idleTimeout);
                await upstream.Content.CopyToAsync(h.Response.Body, errorDeadline.Token);
                return;
            }

            // The edge must not coalesce or buffer events. Disabling the
            // response body feature also prevents a content-length buffer
            // from delaying the first event.
            h.Features.Get<IHttpResponseBodyFeature>()?.DisableBuffering();
            h.Response.Headers["X-Accel-Buffering"] = "no";
            if (string.IsNullOrEmpty(h.Response.Headers["Cache-Control"]))
                h.Response.Headers["Cache-Control"] = "no-cache";
            await h.Response.StartAsync(h.RequestAborted);

            await using var body = await upstream.Content.ReadAsStreamAsync(h.RequestAborted);
            var buffer = ArrayPool<byte>.Shared.Rent(16 * 1024);
            try
            {
                while (true)
                {
                    int read;
                    using (var readDeadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted))
                    {
                        readDeadline.CancelAfter(idleTimeout);
                        read = await body.ReadAsync(buffer, readDeadline.Token);
                    }
                    if (read == 0)
                    {
                        await h.Response.CompleteAsync();
                        return;
                    }
                    await h.Response.Body.WriteAsync(buffer.AsMemory(0, read), h.RequestAborted);
                    await h.Response.Body.FlushAsync(h.RequestAborted);
                }
            }
            finally
            {
                ArrayPool<byte>.Shared.Return(buffer);
            }
        }
        catch (OperationCanceledException) when (h.RequestAborted.IsCancellationRequested)
        {
            // Client disconnected; the linked token already cancelled upstream.
        }
        catch (Exception ex) when (!h.RequestAborted.IsCancellationRequested && ex is HttpRequestException or OperationCanceledException or IOException)
        {
            if (h.Response.HasStarted) h.Abort();
            else await ErrorAsync(h, 503, "UNKNOWN_OUTCOME", "RECONCILE_EXISTING");
        }
    }

    private static bool TryAuthorize(HttpContext h, string? requiredRole, out Task denied)
    {
        denied = Task.CompletedTask;
        if (RuntimeAuthentication.Subject(h.User) is null)
        {
            denied = ErrorAsync(h, 401, "UNAUTHENTICATED", "REAUTH_OR_USER_ACTION");
            return false;
        }
        if (!h.User.IsInRole("Driver") && !h.User.IsInRole("Rider"))
        {
            denied = ErrorAsync(h, 403, "FORBIDDEN", "REAUTH_OR_USER_ACTION");
            return false;
        }
        if (requiredRole is not null && !h.User.IsInRole(requiredRole))
        {
            denied = ErrorAsync(h, 403, "FORBIDDEN", "REAUTH_OR_USER_ACTION");
            return false;
        }
        // Driver routes additionally require Identity's driverApproved claim.
        // Service roles are already rejected above and cannot reach this gate.
        if (requiredRole == "Driver" && !DriverApproval.IsApproved(h.User))
        {
            denied = ErrorAsync(h, 403, DriverApproval.ErrorCode, "REAUTH_OR_USER_ACTION");
            return false;
        }
        return true;
    }

    private static bool TryResolveServiceAddress(IConfiguration config, IHostEnvironment env, string service, out Uri address)
    {
        address = null!;
        return Uri.TryCreate(config[$"Services:{service}BaseUrl"], UriKind.Absolute, out var parsed) &&
            (parsed.Scheme == "https" || env.IsDevelopment() && parsed.Scheme == "http") &&
            string.IsNullOrEmpty(parsed.UserInfo) && string.IsNullOrEmpty(parsed.Query) && string.IsNullOrEmpty(parsed.Fragment) &&
            (address = parsed) is not null;
    }

    private static TimeSpan EventStreamIdleTimeout(IConfiguration config)
    {
        var seconds = config.GetValue("Gateway:EventStreamIdleTimeoutSeconds", (int)DefaultEventStreamIdleTimeout.TotalSeconds);
        return TimeSpan.FromSeconds(Math.Clamp(seconds, 1, 3600));
    }

    private static void CopyResponseHeaders(HttpContext h, HttpResponseMessage response)
    {
        foreach (var header in new[] { "X-Operation-Outcome", "X-Driver-Projection", "X-Projection", "Cache-Control" })
            if (response.Headers.TryGetValues(header, out var value)) h.Response.Headers[header] = value.ToArray();
    }

    private static Task ErrorAsync(HttpContext h, int status, string code, string retry)
    {
        h.Response.StatusCode = status;
        return h.Response.WriteAsJsonAsync(new { code, message = "Authenticated authority is unavailable or access is denied.",
            retryDirective = retry, correlationId = h.TraceIdentifier });
    }
}
