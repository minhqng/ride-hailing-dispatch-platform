// Trip foundation host. Trip FSM, Saga, and PickupChallenge arrive with Member A.
using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

var builder = WebApplication.CreateBuilder(args);

// W3 persistence boundary: TripDbContext is registered only when a Trip-owned
// connection string is configured (ConnectionStrings:TripDatabase, e.g. via
// ConnectionStrings__TripDatabase env). Health endpoints work with or without
// a database; readiness carries no DB dependency (unchanged semantics).
var tripConnection = builder.Configuration.GetConnectionString(TripDbContext.ConnectionStringName);
if (!string.IsNullOrWhiteSpace(tripConnection))
{
    builder.Services.AddDbContext<TripDbContext>(options => options.UseNpgsql(tripConnection));
}

var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "trip" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "trip" }));
app.MapGet("/info", () => Results.Ok(new { service = "trip", status = "foundation" }));

app.Run();

// Visible to Trip.Tests for WebApplicationFactory smoke tests.
public partial class Program;
