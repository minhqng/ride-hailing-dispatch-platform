using System.Net;
using System.Security.Claims;
using System.Text;
using System.Text.Encodings.Web;
using Gateway;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;

namespace Gateway.Tests;

// Test-only scheme mirroring the production claim shape. The client chooses
// the principal with X-Test-Sub / X-Test-Role; absent sub means anonymous.
internal sealed class TestAuthHandler(
    IOptionsMonitor<AuthenticationSchemeOptions> options,
    ILoggerFactory logger,
    UrlEncoder encoder)
    : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
{
    public new const string Scheme = "TestRide";

    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        var sub = Request.Headers["X-Test-Sub"].FirstOrDefault();
        if (string.IsNullOrWhiteSpace(sub))
            return Task.FromResult(AuthenticateResult.NoResult());

        var role = Request.Headers["X-Test-Role"].FirstOrDefault();
        var claims = new List<Claim>
        {
            new(ClaimTypes.NameIdentifier, sub),
            new("sub", sub)
        };
        if (!string.IsNullOrWhiteSpace(role))
        {
            claims.Add(new Claim(ClaimTypes.Role, role));
            claims.Add(new Claim("role", role));
            if (role == "Driver")
            {
                // Production Identity always emits driverApproved; default the
                // test principal to approved and let a test opt out.
                var approved = Request.Headers["X-Test-Driver-Approved"].FirstOrDefault() ?? "true";
                claims.Add(new Claim("driverApproved", approved));
            }
        }
        var principal = new ClaimsPrincipal(new ClaimsIdentity(claims, Scheme));
        return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, Scheme)));
    }
}

// In-process fake Valhalla. Records path/body and can return a status, throw a
// transport failure, or stall long enough for the Gateway deadline to fire.
internal sealed class FakeValhallaHandler : HttpMessageHandler
{
    private readonly object _gate = new();
    private readonly List<(string Path, string Body)> _requests = [];

    public HttpStatusCode Status { get; set; } = HttpStatusCode.OK;
    public string ResponseBody { get; set; } = """{"ok":true}""";
    public string ContentType { get; set; } = "application/json";
    public Exception? Failure { get; set; }
    public TimeSpan? Delay { get; set; }

    public IReadOnlyList<(string Path, string Body)> Requests
    {
        get { lock (_gate) return _requests.ToArray(); }
    }

    protected override async Task<HttpResponseMessage> SendAsync(
        HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var body = request.Content is null
            ? string.Empty
            : await request.Content.ReadAsStringAsync(cancellationToken);
        lock (_gate) _requests.Add((request.RequestUri!.AbsolutePath, body));
        if (Delay is { } delay) await Task.Delay(delay, cancellationToken);
        if (Failure is not null) throw Failure;
        return new HttpResponseMessage(Status)
        {
            Content = new StringContent(ResponseBody, Encoding.UTF8, ContentType)
        };
    }
}

internal static class RoutingTestHost
{
    public static WebApplicationFactory<Program> Create(
        FakeValhallaHandler handler, string? timeoutSeconds = "2") =>
        new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) =>
            {
                var values = new Dictionary<string, string?>
                {
                    ["Routing:ValhallaBaseUrl"] = "http://valhalla.test",
                    ["Routing:Cache:MaxEntries"] = "256",
                    ["Routing:Cache:TtlSeconds"] = "300"
                };
                if (timeoutSeconds is not null) values["Routing:TimeoutSeconds"] = timeoutSeconds;
                config.AddInMemoryCollection(values);
            });
            builder.ConfigureTestServices(services =>
            {
                services.AddAuthentication(TestAuthHandler.Scheme)
                    .AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(TestAuthHandler.Scheme, null);
                services.RemoveAll<ValhallaTransport>();
                services.AddSingleton(new ValhallaTransport(
                    new HttpClient(handler, disposeHandler: false) { Timeout = Timeout.InfiniteTimeSpan }));
            });
        });

    public static HttpRequestMessage JsonPost(
        string path, string body, string? sub = "rider-1", string? role = "Rider")
    {
        var request = new HttpRequestMessage(HttpMethod.Post, path)
        {
            Content = new StringContent(body, Encoding.UTF8, "application/json")
        };
        if (sub is not null) request.Headers.Add("X-Test-Sub", sub);
        if (role is not null) request.Headers.Add("X-Test-Role", role);
        return request;
    }
}
