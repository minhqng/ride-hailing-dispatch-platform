// Driver foundation host. Driver/Vehicle/Location authority arrives with Member B (W04+).
// W03 (B-W03-01/B-W03-06): service boundary + owned-DB config + health only. No FSM/OCC.
using Driver.Infrastructure;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new DriverDbOptions());
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "driver" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "driver" }));
app.MapGet("/info", () => Results.Ok(new { service = "driver", status = "foundation" }));

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
