// Payment foundation host. Simulator semantics arrive with Member C.
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "payment" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "payment" }));
app.MapGet("/info", () => Results.Ok(new { service = "payment", status = "foundation" }));

app.Run();

// Visible to Payment.Tests for WebApplicationFactory smoke tests.
public partial class Program;
