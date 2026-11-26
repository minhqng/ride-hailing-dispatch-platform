using RideHailing.Security;

namespace Gateway;

public static class MobileAuthorityRoutes
{
    public static void MapMobileAuthorityRoutes(this WebApplication app)
    {
        foreach (var route in new[] { "/rides", "/rides/{**path}", "/driver/rides", "/driver/rides/{**path}", "/driver-offers/current" })
            app.MapMethods(route, ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Trip"));
        app.MapMethods("/driver/{**path}", ["GET", "POST"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Driver"));
        // Rider-only privacy-limited read model. Forwarded only when the
        // Matching authority URL is configured; the Matching service enforces
        // the same Rider policy again at its own edge.
        app.MapMethods("/nearby-drivers", ["GET"], (HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env) => ForwardAsync(h, clients, config, env, "Matching", requiredRole: "Rider"));
    }

    private static async Task ForwardAsync(HttpContext h, IHttpClientFactory clients, IConfiguration config, IHostEnvironment env, string service, string? requiredRole = null)
    {
        if (RuntimeAuthentication.Subject(h.User) is null) { await ErrorAsync(h, 401, "UNAUTHENTICATED", "REAUTH_OR_USER_ACTION"); return; }
        if (!h.User.IsInRole("Driver") && !h.User.IsInRole("Rider")) { await ErrorAsync(h, 403, "FORBIDDEN", "REAUTH_OR_USER_ACTION"); return; }
        if (requiredRole is not null && !h.User.IsInRole(requiredRole)) { await ErrorAsync(h, 403, "FORBIDDEN", "REAUTH_OR_USER_ACTION"); return; }
        if (!Uri.TryCreate(config[$"Services:{service}BaseUrl"], UriKind.Absolute, out var address) ||
            address.Scheme != "https" && !(env.IsDevelopment() && address.Scheme == "http") ||
            !string.IsNullOrEmpty(address.UserInfo) || !string.IsNullOrEmpty(address.Query) || !string.IsNullOrEmpty(address.Fragment))
        { await ErrorAsync(h, 503, "DEPENDENCY_UNAVAILABLE", "RECONCILE_EXISTING"); return; }
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            var target = new Uri(address, h.Request.Path + h.Request.QueryString);
            var path = target.AbsolutePath;
            var allowed = service == "Driver" ? path.StartsWith("/driver/", StringComparison.Ordinal) :
                service == "Matching" ? path == "/nearby-drivers" :
                path == "/rides" || path.StartsWith("/rides/", StringComparison.Ordinal) ||
                path == "/driver/rides" || path.StartsWith("/driver/rides/", StringComparison.Ordinal) ||
                path == "/driver-offers/current";
            if (!allowed) { await ErrorAsync(h, 404, "NOT_FOUND", "DO_NOT_RETRY"); return; }
            using var request = new HttpRequestMessage(new HttpMethod(h.Request.Method), target);
            if (h.Request.Method == "POST")
            {
                request.Content = new StreamContent(h.Request.Body);
                if (h.Request.ContentType is { } type) request.Content.Headers.TryAddWithoutValidation("Content-Type", type);
            }
            foreach (var header in new[] { "Authorization", "Idempotency-Key", "traceparent", "tracestate", "X-Correlation-Id" })
                if (h.Request.Headers.TryGetValue(header, out var value)) request.Headers.TryAddWithoutValidation(header, value.ToArray());
            using var response = await clients.CreateClient("MobileProxy").SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            h.Response.StatusCode = (int)response.StatusCode;
            if (response.Content.Headers.ContentType is { } contentType) h.Response.ContentType = contentType.ToString();
            foreach (var header in new[] { "X-Operation-Outcome", "X-Driver-Projection", "X-Projection", "Cache-Control" })
                if (response.Headers.TryGetValues(header, out var value)) h.Response.Headers[header] = value.ToArray();
            await response.Content.CopyToAsync(h.Response.Body, deadline.Token);
        }
        catch (Exception ex) when (!h.RequestAborted.IsCancellationRequested && ex is HttpRequestException or OperationCanceledException or IOException)
        {
            if (h.Response.HasStarted) h.Abort();
            else await ErrorAsync(h, 503, "UNKNOWN_OUTCOME", "RECONCILE_EXISTING");
        }
    }

    private static Task ErrorAsync(HttpContext h, int status, string code, string retry)
    {
        h.Response.StatusCode = status;
        return h.Response.WriteAsJsonAsync(new { code, message = "Authenticated authority is unavailable or access is denied.",
            retryDirective = retry, correlationId = h.TraceIdentifier });
    }
}
