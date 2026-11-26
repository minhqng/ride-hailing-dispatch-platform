using System.Buffers;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;

namespace Gateway;

// Thin seam over the Gateway's outbound HTTP client so tests can replace the
// transport without reaching into IHttpClientFactory internals.
public sealed class ValhallaTransport(HttpClient client)
{
    public HttpClient Client { get; } = client;
}

/// <summary>
/// Authenticated Rider/Driver edge for Valhalla route, matrix and map-matching
/// actions. The Android app must call these routes instead of publishing the
/// Valhalla port. Bodies are forwarded unchanged; 2xx and 4xx are passed
/// through byte-for-byte, while upstream failures and timeouts collapse into
/// one stable envelope. Only successful route/matrix responses are cached.
/// </summary>
public static class RoutingRoutes
{
    public const string ClientPolicy = "RoutingClient";
    public const double DefaultTimeoutSeconds = 7;

    private const int MaxRequestBytes = 64 * 1024;
    private const int MaxCacheEntryBytes = 512 * 1024;

    private static readonly string[] ForwardedHeaders =
        ["Accept", "traceparent", "tracestate", "X-Correlation-Id"];

    public static void MapRoutingRoutes(this WebApplication app)
    {
        app.MapPost("/routing/route", (HttpContext h, ValhallaTransport transport, IConfiguration config,
                IHostEnvironment env, RoutingResponseCache cache) =>
                ForwardAsync(h, transport, config, env, cache, "route", cacheable: true))
            .RequireAuthorization(ClientPolicy)
            .WithName("RoutingRoute");

        app.MapPost("/routing/sources_to_targets", (HttpContext h, ValhallaTransport transport, IConfiguration config,
                IHostEnvironment env, RoutingResponseCache cache) =>
                ForwardAsync(h, transport, config, env, cache, "sources_to_targets", cacheable: true))
            .RequireAuthorization(ClientPolicy)
            .WithName("RoutingSourcesToTargets");

        app.MapPost("/routing/trace_route", (HttpContext h, ValhallaTransport transport, IConfiguration config,
                IHostEnvironment env, RoutingResponseCache cache) =>
                ForwardAsync(h, transport, config, env, cache, "trace_route", cacheable: false))
            .RequireAuthorization(ClientPolicy)
            .WithName("RoutingTraceRoute");
    }

    private static async Task ForwardAsync(HttpContext h, ValhallaTransport transport, IConfiguration config,
        IHostEnvironment env, RoutingResponseCache cache, string action, bool cacheable)
    {
        if (!TryGetBaseAddress(config, env, out var baseAddress))
        {
            await ErrorAsync(h, StatusCodes.Status503ServiceUnavailable, "ROUTING_NOT_CONFIGURED",
                "RECONCILE_EXISTING", "Routing is not configured.");
            return;
        }

        var body = await ReadBodyAsync(h);
        if (body is null)
        {
            await ErrorAsync(h, StatusCodes.Status413PayloadTooLarge, "PAYLOAD_TOO_LARGE",
                "DO_NOT_RETRY", "Routing request body is too large.");
            return;
        }

        var cacheKey = cacheable ? RoutingCacheKey.TryCreate(action, body) : null;
        if (cacheKey is not null && cache.TryGet(cacheKey, out var cached))
        {
            h.Response.StatusCode = cached.StatusCode;
            if (cached.ContentType is not null) h.Response.ContentType = cached.ContentType;
            await h.Response.Body.WriteAsync(cached.Body, h.RequestAborted);
            return;
        }

        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(h.RequestAborted);
        deadline.CancelAfter(ResolveTimeout(config));

        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, new Uri(baseAddress, action));
            request.Content = new ByteArrayContent(body);
            if (h.Request.ContentType is { } contentType)
                request.Content.Headers.TryAddWithoutValidation("Content-Type", contentType);
            foreach (var header in ForwardedHeaders)
                if (h.Request.Headers.TryGetValue(header, out var values))
                    request.Headers.TryAddWithoutValidation(header, values.ToArray());

            // Authorization is deliberately not forwarded: Valhalla is internal
            // and has no user identity. Secrets never enter logs.
            using var response = await transport.Client.SendAsync(
                request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            var responseBody = await response.Content.ReadAsByteArrayAsync(deadline.Token);
            var status = (int)response.StatusCode;
            var responseContentType = response.Content.Headers.ContentType?.ToString();

            if (status is >= 200 and < 300)
            {
                if (cacheKey is not null && responseBody.Length <= MaxCacheEntryBytes)
                    cache.Set(cacheKey, new RoutingResponseCache.Entry(status, responseContentType, responseBody));
                await WritePassThroughAsync(h, status, responseContentType, responseBody);
            }
            else if (status is >= 400 and < 500)
            {
                await WritePassThroughAsync(h, status, responseContentType, responseBody);
            }
            else
            {
                await ErrorAsync(h, StatusCodes.Status503ServiceUnavailable, "ROUTING_UPSTREAM_ERROR",
                    "RETRY_WITH_BACKOFF", "Routing service is temporarily unavailable.");
            }
        }
        catch (OperationCanceledException) when (!h.RequestAborted.IsCancellationRequested)
        {
            await FailAsync(h, StatusCodes.Status504GatewayTimeout, "ROUTING_TIMEOUT",
                "RETRY_WITH_BACKOFF", "Routing request timed out.");
        }
        catch (HttpRequestException) when (!h.RequestAborted.IsCancellationRequested)
        {
            await FailAsync(h, StatusCodes.Status503ServiceUnavailable, "ROUTING_UNAVAILABLE",
                "RETRY_WITH_BACKOFF", "Routing service is unavailable.");
        }
        catch (IOException) when (!h.RequestAborted.IsCancellationRequested)
        {
            await FailAsync(h, StatusCodes.Status503ServiceUnavailable, "ROUTING_UNAVAILABLE",
                "RETRY_WITH_BACKOFF", "Routing service is unavailable.");
        }
    }

    private static bool TryGetBaseAddress(IConfiguration config, IHostEnvironment env, out Uri address)
    {
        address = null!;
        if (!Uri.TryCreate(config["Routing:ValhallaBaseUrl"], UriKind.Absolute, out var parsed) ||
            string.IsNullOrEmpty(parsed.Host) ||
            (parsed.Scheme != Uri.UriSchemeHttps && !(env.IsDevelopment() && parsed.Scheme == Uri.UriSchemeHttp)) ||
            !string.IsNullOrEmpty(parsed.UserInfo) ||
            !string.IsNullOrEmpty(parsed.Query) ||
            !string.IsNullOrEmpty(parsed.Fragment))
            return false;

        var builder = new UriBuilder(parsed);
        if (!builder.Path.EndsWith('/')) builder.Path += "/";
        address = builder.Uri;
        return true;
    }

    private static TimeSpan ResolveTimeout(IConfiguration config)
    {
        var seconds = DefaultTimeoutSeconds;
        if (double.TryParse(config["Routing:TimeoutSeconds"], NumberStyles.Float,
                CultureInfo.InvariantCulture, out var configured) && double.IsFinite(configured) && configured > 0)
            seconds = configured;
        // Keep a test override possible while never allowing an unbounded wait.
        return TimeSpan.FromSeconds(Math.Clamp(seconds, 0.05, 8));
    }

    private static async Task<byte[]?> ReadBodyAsync(HttpContext h)
    {
        if (h.Request.ContentLength is > MaxRequestBytes) return null;
        using var buffer = new MemoryStream();
        var chunk = new byte[8192];
        int read;
        while ((read = await h.Request.Body.ReadAsync(chunk.AsMemory(), h.RequestAborted)) > 0)
        {
            if (buffer.Length + read > MaxRequestBytes) return null;
            buffer.Write(chunk, 0, read);
        }
        return buffer.ToArray();
    }

    private static async Task WritePassThroughAsync(HttpContext h, int status, string? contentType, byte[] body)
    {
        h.Response.StatusCode = status;
        if (!string.IsNullOrEmpty(contentType)) h.Response.ContentType = contentType;
        if (body.Length > 0) await h.Response.Body.WriteAsync(body, h.RequestAborted);
    }

    private static async Task FailAsync(HttpContext h, int status, string code, string retry, string message)
    {
        if (h.Response.HasStarted)
        {
            h.Abort();
            return;
        }
        await ErrorAsync(h, status, code, retry, message);
    }

    private static Task ErrorAsync(HttpContext h, int status, string code, string retry, string message)
    {
        h.Response.StatusCode = status;
        return h.Response.WriteAsJsonAsync(new
        {
            code,
            message,
            retryDirective = retry,
            correlationId = h.TraceIdentifier
        }, h.RequestAborted);
    }

    /// <summary>
    /// Canonical cache key: SHA-256 of the request JSON with object properties
    /// sorted, costing trimmed/lower-cased, and lat/lon rounded to six decimal
    /// places (about 0.11 m). Array order is preserved because route stops and
    /// matrix source/target order change the answer. Anything that does not
    /// look like a route/matrix request is simply not cached.
    /// </summary>
    internal static class RoutingCacheKey
    {
        private const int MaxCanonicalBytes = 16 * 1024;
        private const int MaxRouteLocations = 64;
        private const int MaxMatrixPoints = 128;

        public static string? TryCreate(string action, ReadOnlySpan<byte> body)
        {
            if (body.IsEmpty) return null;
            try
            {
                using var document = JsonDocument.Parse(body.ToArray());
                var root = document.RootElement;
                if (root.ValueKind != JsonValueKind.Object || !HasValidShape(root, action)) return null;

                var buffer = new ArrayBufferWriter<byte>(Math.Min(body.Length, MaxCanonicalBytes));
                using (var writer = new Utf8JsonWriter(buffer))
                {
                    WriteCanonical(writer, root);
                    writer.Flush();
                }
                if (buffer.WrittenCount > MaxCanonicalBytes) return null;
                var hash = SHA256.HashData(buffer.WrittenSpan);
                return action + ":" + Convert.ToHexString(hash);
            }
            catch (JsonException)
            {
                return null;
            }
        }

        private static bool HasValidShape(JsonElement root, string action)
        {
            if (!root.TryGetProperty("costing", out var costing) ||
                costing.ValueKind != JsonValueKind.String ||
                string.IsNullOrWhiteSpace(costing.GetString()))
                return false;

            if (action == "route")
                return TryValidatePoints(root, "locations", 2, MaxRouteLocations);

            if (action == "sources_to_targets")
            {
                if (!TryValidatePoints(root, "sources", 1, MaxMatrixPoints) ||
                    !TryValidatePoints(root, "targets", 1, MaxMatrixPoints))
                    return false;
                return root.GetProperty("sources").GetArrayLength() +
                       root.GetProperty("targets").GetArrayLength() <= MaxMatrixPoints;
            }

            return false;
        }

        private static bool TryValidatePoints(JsonElement root, string property, int min, int max)
        {
            if (!root.TryGetProperty(property, out var array) || array.ValueKind != JsonValueKind.Array)
                return false;
            var count = array.GetArrayLength();
            if (count < min || count > max) return false;
            foreach (var point in array.EnumerateArray())
            {
                if (point.ValueKind != JsonValueKind.Object ||
                    !point.TryGetProperty("lat", out var lat) || lat.ValueKind != JsonValueKind.Number ||
                    !point.TryGetProperty("lon", out var lon) || lon.ValueKind != JsonValueKind.Number)
                    return false;
            }
            return true;
        }

        private static void WriteCanonical(Utf8JsonWriter writer, JsonElement element)
        {
            switch (element.ValueKind)
            {
                case JsonValueKind.Object:
                    writer.WriteStartObject();
                    foreach (var property in element.EnumerateObject().OrderBy(p => p.Name, StringComparer.Ordinal))
                    {
                        writer.WritePropertyName(property.Name);
                        WriteCanonicalValue(writer, property);
                    }
                    writer.WriteEndObject();
                    break;
                case JsonValueKind.Array:
                    writer.WriteStartArray();
                    foreach (var item in element.EnumerateArray()) WriteCanonical(writer, item);
                    writer.WriteEndArray();
                    break;
                case JsonValueKind.String:
                    writer.WriteStringValue(element.GetString());
                    break;
                case JsonValueKind.Number:
                    writer.WriteRawValue(element.GetRawText(), skipInputValidation: true);
                    break;
                case JsonValueKind.True:
                    writer.WriteBooleanValue(true);
                    break;
                case JsonValueKind.False:
                    writer.WriteBooleanValue(false);
                    break;
                default:
                    writer.WriteNullValue();
                    break;
            }
        }

        private static void WriteCanonicalValue(Utf8JsonWriter writer, JsonProperty property)
        {
            var value = property.Value;
            if (value.ValueKind == JsonValueKind.Number && property.Name is "lat" or "lon")
            {
                var rounded = Math.Round(value.GetDouble(), 6, MidpointRounding.AwayFromZero);
                writer.WriteNumberValue(rounded == 0 ? 0d : rounded);
                return;
            }
            if (value.ValueKind == JsonValueKind.String && property.Name == "costing")
            {
                writer.WriteStringValue(value.GetString()!.Trim().ToLowerInvariant());
                return;
            }
            WriteCanonical(writer, value);
        }
    }
}
