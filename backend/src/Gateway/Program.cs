// API edge only: authenticated mobile routes forward to their aggregate owners.
using System.Diagnostics;
using OpenTelemetry.Resources;
using OpenTelemetry.Trace;
using Gateway;
using RideHailing.Security;

var builder = WebApplication.CreateBuilder(args);
var serviceInstanceId = $"gateway-{Environment.MachineName}-{Guid.NewGuid():N}";
builder.Services.AddOpenTelemetry()
    .ConfigureResource(resource => resource
        .AddService("ride-hailing-gateway", serviceInstanceId: serviceInstanceId)
        .AddAttributes([new KeyValuePair<string, object>("deployment.environment", builder.Environment.EnvironmentName)]))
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
builder.Services.AddHttpClient("MobileProxy").ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false });
var app = builder.Build();
app.UseAuthentication();
app.MapMobileAuthorityRoutes();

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
