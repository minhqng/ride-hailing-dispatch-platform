// Matching foundation host. Round/Stage/Attempt and Redis projection arrive with Member B (W04+).
// W03 (B-W03-02/B-W03-06): boundary + owned-DB/Redis config + Driver client shell + health only.
using Matching.Infrastructure;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new MatchingDbOptions());
builder.Services.AddSingleton(new MatchingRedisOptions());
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
