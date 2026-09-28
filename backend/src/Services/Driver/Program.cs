// Driver foundation host. Driver/Vehicle/Location authority arrives with Member B.
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "driver" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "driver" }));
app.MapGet("/info", () => Results.Ok(new { service = "driver", status = "foundation" }));

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
