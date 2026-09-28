// Matching foundation host. Round/Stage/Attempt and Redis projection arrive with Member B.
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "matching" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "matching" }));
app.MapGet("/info", () => Results.Ok(new { service = "matching", status = "foundation" }));

app.Run();

// Visible to Matching.Tests for WebApplicationFactory smoke tests.
public partial class Program;
