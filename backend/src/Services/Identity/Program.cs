// Identity foundation host. Account/role/token behavior arrives with its owner.
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "identity" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "identity" }));
app.MapGet("/info", () => Results.Ok(new { service = "identity", status = "foundation" }));

app.Run();

// Visible to Identity.Tests for WebApplicationFactory smoke tests.
public partial class Program;
