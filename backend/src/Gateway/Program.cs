// API edge only: authenticated mobile routes forward to their aggregate owners.
using System.Diagnostics;
using OpenTelemetry.Trace;
using Gateway;
using RideHailing.Observability;
using RideHailing.Security;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddOpenTelemetry()
    .ConfigureResource(resource => ServiceTelemetry.Configure(
        resource, "ride-hailing-gateway", builder.Environment.EnvironmentName))
    .WithTracing(tracing =>
    {
        tracing
        .AddAspNetCoreInstrumentation()
        .AddHttpClientInstrumentation()
        .AddSource("RideHailing.Gateway");
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
            tracing.AddOtlpExporter();
    });
builder.Services.AddHttpClient("trace-sample");
builder.Services.AddConfiguredRideBearer(builder.Configuration);
builder.Services.AddAuthorization(options =>
{
    // Same Rider/Driver identity gate as the mobile authority routes. Service
    // identities are not accepted: routing is a user-facing edge, not an
    // internal service API.
    options.AddPolicy(RoutingRoutes.ClientPolicy, policy => policy
        .RequireAuthenticatedUser()
        .RequireRole("Rider", "Driver")
        .RequireAssertion(context => RuntimeAuthentication.Subject(context.User) is not null));
});
builder.Services.AddHttpClient("MobileProxy").ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false });
// SSE is long-lived: the default 100 s HttpClient timeout would cut every
// stream. The route owns an idle read deadline instead, and redirects stay off.
builder.Services.AddHttpClient("MobileStreamProxy", client => client.Timeout = Timeout.InfiniteTimeSpan)
    .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false });
// The per-request deadline is owned by RoutingRoutes; the client itself must
// not impose a second, different timeout.
builder.Services.AddHttpClient<ValhallaTransport>(client => client.Timeout = Timeout.InfiniteTimeSpan)
    .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false });
builder.Services.AddSingleton(_ => new RoutingResponseCache(
    Math.Max(1, builder.Configuration.GetValue("Routing:Cache:MaxEntries", 256)),
    Math.Max(1, builder.Configuration.GetValue("Routing:Cache:MaxBytes", 32 * 1024 * 1024)),
    TimeSpan.FromSeconds(Math.Max(1, builder.Configuration.GetValue("Routing:Cache:TtlSeconds", 300)))));
var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();
app.MapMobileAuthorityRoutes();
app.MapRoutingRoutes();

var gatewayActivitySource = new ActivitySource("RideHailing.Gateway");

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "gateway" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "gateway" }));
app.MapGet("/info", () => Results.Ok(new { service = "gateway", status = "foundation" }));
if (app.Environment.IsDevelopment())
app.MapGet("/dev/trace-sample", async (IHttpClientFactory clients) =>
{
    using var activity = gatewayActivitySource.StartActivity("foundation.trace.sample");
    activity?.SetTag("sample.kind", "bootstrap");
    var target = builder.Configuration["TRACE_SAMPLE_TARGET"] ?? "http://identity:8080/health/live";
    using var response = await clients.CreateClient("trace-sample").GetAsync(target);
    response.EnsureSuccessStatusCode();
    return Results.Ok(new
    {
        service = "gateway",
        message = "trace emitted",
        traceId = Activity.Current?.TraceId.ToString()
    });
}).WithName("FoundationTraceSample");

app.Run();

// Visible to Gateway.Tests for WebApplicationFactory smoke tests.
public partial class Program;
