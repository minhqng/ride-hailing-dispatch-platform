using System.Net;
using System.Net.Http.Headers;
using System.Text;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

namespace Gateway.Tests;

// In-process fake Trip edge. Records method/path/headers/body and either
// returns a fixed JSON response, throws a transport failure, or serves a
// caller-supplied response (used for gated SSE streams).
internal sealed class FakeTripHandler : HttpMessageHandler
{
    private readonly object _gate = new();
    private readonly List<RecordedRequest> _requests = [];

    public HttpStatusCode Status { get; set; } = HttpStatusCode.OK;
    public string ContentType { get; set; } = "application/json";
    public string ResponseBody { get; set; } = """{"ok":true}""";
    public Exception? Failure { get; set; }
    public TimeSpan? Delay { get; set; }
    public Func<HttpRequestMessage, HttpResponseMessage>? Responder { get; set; }

    public IReadOnlyList<RecordedRequest> Requests
    {
        get { lock (_gate) return _requests.ToArray(); }
    }

    protected override async Task<HttpResponseMessage> SendAsync(
        HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var body = request.Content is null
            ? string.Empty
            : await request.Content.ReadAsStringAsync(cancellationToken);
        var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var header in request.Headers) headers[header.Key] = string.Join(",", header.Value);
        if (request.Content is not null)
            foreach (var header in request.Content.Headers) headers[header.Key] = string.Join(",", header.Value);

        lock (_gate) _requests.Add(new RecordedRequest(
            request.Method.Method, request.RequestUri!.Host, request.RequestUri.PathAndQuery, headers, body));

        if (Delay is { } delay) await Task.Delay(delay, cancellationToken);
        if (Failure is not null) throw Failure;
        if (Responder is not null) return Responder(request);
        return new HttpResponseMessage(Status)
        {
            Content = new StringContent(ResponseBody, Encoding.UTF8, ContentType)
        };
    }
}

internal sealed record RecordedRequest(
    string Method,
    string Host,
    string PathAndQuery,
    IReadOnlyDictionary<string, string> Headers,
    string Body)
{
    public string Path => PathAndQuery.Split('?', 2)[0];
    public string? Header(string name) => Headers.TryGetValue(name, out var value) ? value : null;
}

// SSE body that yields the first event immediately, then blocks until the
// test releases the second one. If the Gateway buffers the response instead
// of streaming it, the client's first read can never complete.
internal sealed class GatedEventStream(byte[][] chunks, TaskCompletionSource? release = null) : Stream
{
    private int _chunk;
    private int _offset;
    private bool _released;

    public TaskCompletionSource Release { get; } = release ?? new(TaskCreationOptions.RunContinuationsAsynchronously);

    public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
    {
        while (true)
        {
            if (_chunk >= chunks.Length) return 0;
            if (_chunk == 1 && !_released)
            {
                await Release.Task.WaitAsync(cancellationToken);
                _released = true;
            }

            var remaining = chunks[_chunk].AsMemory(_offset);
            var count = Math.Min(buffer.Length, remaining.Length);
            remaining[..count].CopyTo(buffer);
            _offset += count;
            if (_offset == chunks[_chunk].Length)
            {
                _chunk++;
                _offset = 0;
            }
            return count;
        }
    }

    public override Task<int> ReadAsync(byte[] buffer, int offset, int count, CancellationToken cancellationToken) =>
        ReadAsync(buffer.AsMemory(offset, count), cancellationToken).AsTask();

    public override int Read(byte[] buffer, int offset, int count) =>
        ReadAsync(buffer.AsMemory(offset, count)).AsTask().GetAwaiter().GetResult();

    public override bool CanRead => true;
    public override bool CanSeek => false;
    public override bool CanWrite => false;
    public override long Length => throw new NotSupportedException();
    public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
    public override void Flush() { }
    public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
    public override void SetLength(long value) => throw new NotSupportedException();
    public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
}

internal static class MobileTestHost
{
    public static WebApplicationFactory<Program> Create(
        FakeTripHandler mobileProxy,
        FakeTripHandler streamProxy,
        string? idleTimeoutSeconds = null) =>
        new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) =>
                config.AddInMemoryCollection(new Dictionary<string, string?>
                {
                    ["Services:TripBaseUrl"] = "http://trip.test",
                    ["Services:DriverBaseUrl"] = "http://driver.test",
                    ["Services:MatchingBaseUrl"] = "http://matching.test",
                    // Identity route coverage (P1-2 PATCH /auth/me) needs a
                    // resolvable address; the fake proxy handler receives it.
                    ["Services:IdentityBaseUrl"] = "http://identity.test",
                    ["Gateway:EventStreamIdleTimeoutSeconds"] = idleTimeoutSeconds ?? "600"
                }));
            builder.ConfigureTestServices(services =>
            {
                services.AddAuthentication(TestAuthHandler.Scheme)
                    .AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(TestAuthHandler.Scheme, null);
                services.AddHttpClient("MobileProxy")
                    .ConfigurePrimaryHttpMessageHandler(() => mobileProxy);
                services.AddHttpClient("MobileStreamProxy")
                    .ConfigurePrimaryHttpMessageHandler(() => streamProxy);
            });
        });

    public static HttpRequestMessage JsonPost(
        string path, string body, string? sub, string? role, string? authorization = null)
    {
        var request = new HttpRequestMessage(HttpMethod.Post, path)
        {
            Content = new StringContent(body, Encoding.UTF8, "application/json")
        };
        request.Headers.Add("Idempotency-Key", "quote-test-key");
        return Authenticate(request, sub, role, authorization);
    }

    public static HttpRequestMessage Get(
        string path, string? sub, string? role, string? authorization = null, string? lastEventId = null,
        bool? driverApproved = null)
    {
        var request = new HttpRequestMessage(HttpMethod.Get, path);
        if (lastEventId is not null) request.Headers.TryAddWithoutValidation("Last-Event-ID", lastEventId);
        return Authenticate(request, sub, role, authorization, driverApproved);
    }

    private static HttpRequestMessage Authenticate(
        HttpRequestMessage request, string? sub, string? role, string? authorization,
        bool? driverApproved = null)
    {
        if (sub is not null) request.Headers.Add("X-Test-Sub", sub);
        if (role is not null) request.Headers.Add("X-Test-Role", role);
        if (driverApproved is false) request.Headers.Add("X-Test-Driver-Approved", "false");
        if (authorization is not null) request.Headers.TryAddWithoutValidation("Authorization", authorization);
        return request;
    }

    public static HttpResponseMessage EventStream(
        string firstEvent, string secondEvent, TaskCompletionSource release,
        HttpStatusCode status = HttpStatusCode.OK) =>
        EventStream(new GatedEventStream(
            [Encoding.UTF8.GetBytes(firstEvent), Encoding.UTF8.GetBytes(secondEvent)], release), status);

    public static HttpResponseMessage EventStream(GatedEventStream stream, HttpStatusCode status = HttpStatusCode.OK)
    {
        var response = new HttpResponseMessage(status) { Content = new StreamContent(stream) };
        response.Content.Headers.ContentType = new MediaTypeHeaderValue("text/event-stream")
        {
            CharSet = "utf-8"
        };
        response.Headers.CacheControl = new CacheControlHeaderValue { NoCache = true };
        response.Headers.TryAddWithoutValidation("X-Operation-Outcome", "streaming");
        return response;
    }

    public static async Task<string> ReadAtLeastAsync(Stream stream, int length, TimeSpan timeout)
    {
        using var deadline = new CancellationTokenSource(timeout);
        var buffer = new byte[length];
        var read = 0;
        while (read < length)
        {
            var count = await stream.ReadAsync(buffer.AsMemory(read), deadline.Token);
            if (count == 0) break;
            read += count;
        }
        return Encoding.UTF8.GetString(buffer, 0, read);
    }

    public static async Task<string> ReadToEndAsync(Stream stream, TimeSpan timeout)
    {
        using var deadline = new CancellationTokenSource(timeout);
        using var buffer = new MemoryStream();
        await stream.CopyToAsync(buffer, deadline.Token);
        return Encoding.UTF8.GetString(buffer.ToArray());
    }
}
