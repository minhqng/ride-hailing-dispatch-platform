// Trip foundation host. Trip FSM, Saga, and PickupChallenge arrive with Member A.
var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "trip" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "trip" }));
app.MapGet("/info", () => Results.Ok(new { service = "trip", status = "foundation" }));

app.Run();

// Visible to Trip.Tests for WebApplicationFactory smoke tests.
public partial class Program;
