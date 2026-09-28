// Gateway foundation host. API edge only — no business aggregate lives here.
// YARP routing is the planned architecture choice but is NOT configured until
// the first real Gateway routing task (foundation must not carry unused deps).
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "gateway" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "gateway" }));
app.MapGet("/info", () => Results.Ok(new { service = "gateway", status = "foundation" }));

app.Run();

// Visible to Gateway.Tests for WebApplicationFactory smoke tests.
public partial class Program;
