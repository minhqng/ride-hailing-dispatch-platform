// Matching foundation host. Round/Stage/Attempt and Redis projection arrive with Member B (W04+).
// W03 (B-W03-02/B-W03-06): boundary + owned-DB/Redis config + Driver client shell + health only.
// W05 Slice 1 (B-W05-01/03): derived Redis discovery + versioned server policy (pure computation,
// no durability, no reservation).
using Matching.Domain;
using Matching.Infrastructure;
using StackExchange.Redis;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new MatchingDbOptions());
builder.Services.AddSingleton(new MatchingRedisOptions());
// B-W05-03: server-side policy only. Validated at startup so bad static
// config fails deployment, never random per-request calls.
var matchingPolicy = MatchingPolicy.FromEnvironment();
matchingPolicy.ThrowIfInvalid();
builder.Services.AddSingleton(matchingPolicy);
// One reusable process-level multiplexer owned by Matching (W4 lifecycle pattern:
// created on first use, AbortOnConnectFail=false so health stays green when Redis
// is down; discovery failure degrades, never blocks). No Driver reference.
builder.Services.AddSingleton<IConnectionMultiplexer>(sp =>
{
    var options = sp.GetRequiredService<MatchingRedisOptions>();
    return ConnectionMultiplexer.Connect(new ConfigurationOptions
    {
        EndPoints = { $"{options.Host}:{options.Port}" },
        AbortOnConnectFail = false,
        ConnectTimeout = 2000,
    });
});
builder.Services.AddSingleton<CandidateDiscoveryAdapter>();
builder.Services.AddHttpClient<DriverApiClient>(c =>
{
    // PROVISIONAL (B-W03-02): env name + default URL need C review.
    // Exact endpoint paths are executable detail, not frozen by 00–04.
    var baseUrl = Environment.GetEnvironmentVariable("DRIVER_BASE_URL") ?? "http://driver:8080";
    c.BaseAddress = new Uri(baseUrl);
});
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "matching" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "matching" }));
app.MapGet("/info", () => Results.Ok(new { service = "matching", status = "foundation" }));

app.Run();

// Visible to Matching.Tests for WebApplicationFactory smoke tests.
public partial class Program;
