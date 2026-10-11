// Driver foundation host. Driver/Vehicle/Location authority arrives with Member B (W04+).
// W03 (B-W03-01/B-W03-06): service boundary + owned-DB config + health only. No FSM/OCC.
using Driver.Infrastructure;
using StackExchange.Redis;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new DriverDbOptions());
// W4 derived projection wiring (B-W04-06). The multiplexer is created lazily
// on first projection use with AbortOnConnectFail=false, so health endpoints
// stay green when Redis is down; projection failure degrades, never blocks.
builder.Services.AddSingleton(new DriverProjectionRedisOptions());
builder.Services.AddSingleton<IConnectionMultiplexer>(sp =>
{
    var options = sp.GetRequiredService<DriverProjectionRedisOptions>();
    return ConnectionMultiplexer.Connect(new ConfigurationOptions
    {
        EndPoints = { $"{options.Host}:{options.Port}" },
        AbortOnConnectFail = false,
        ConnectTimeout = 2000,
    });
});
builder.Services.AddSingleton<DriverProjectionUpdater>();
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "driver" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "driver" }));
app.MapGet("/info", () => Results.Ok(new { service = "driver", status = "foundation" }));

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
