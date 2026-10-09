// Driver service host (Member B).
// W03: service boundary + owned-DB config + health only.
// W4: derived Redis projection wiring (discovery only, never authority).
// W6 (B-W06-01…B-W06-04): Driver-owned reservation persistence
// (drivers table) + ReserveDriverService application primitive behind the
// required DriverDatabase configuration. No auto-migration at startup:
// tests migrate explicitly; deployment migration strategy belongs to
// repository/platform conventions. No ReserveDriver HTTP route in W6 (the
// primitive is DI-usable for future orchestration; W7 owns remote calls).
// W7 Slice 1 (B-W07-01…B-W07-03): durable reservation history,
// ReleaseDriverService, GoOfflineService, QueryReservationOutcomeService —
// still no HTTP routes, no cross-service access, no auto-migration.
using Driver.Application;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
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

// W6 durable reservation graph. Registered only when the Driver-owned
// connection string is configured (ConnectionStrings:DriverDatabase):
// without it no authoritative reservation can execute, so readiness must
// say so (W5/platform doctrine). /health/live stays green for process
// bootstrap either way.
var driverConnection = builder.Configuration.GetConnectionString(DriverDbContext.ConnectionStringName);
var driverDbConfigured = !string.IsNullOrWhiteSpace(driverConnection);
if (driverDbConfigured)
{
    builder.Services.AddDbContext<DriverDbContext>(options => options.UseNpgsql(driverConnection));
    // Production clock for created_at/updated_at writes.
    builder.Services.AddSingleton<TimeProvider>(TimeProvider.System);
    // W6 owns no authoritative location, so the only valid projection seam
    // is an explicit deferred marker — never fabricated coordinates.
    builder.Services.AddSingleton<IDriverReservationProjection, DeferredDriverReservationProjection>();
    // Scoped application service: per-operation state only, fresh
    // DbConnections per call; all dependencies are singletons so no
    // scoped-into-singleton violation. Resolvable only when the required
    // Driver database is configured — never falsely usable without it.
    builder.Services.AddScoped<ReserveDriverService>();
    // W7 Slice 1 Driver-local authority (B-W07-01…B-W07-03): persisted
    // GoOffline arbitration, guarded ReleaseDriver with durable history
    // fencing, and the read-only reservation outcome lookup. Same lifetime
    // and configuration gate as ReserveDriverService; no HTTP routes, no
    // cross-service access.
    builder.Services.AddScoped<ReleaseDriverService>();
    builder.Services.AddScoped<GoOfflineService>();
    builder.Services.AddScoped<QueryReservationOutcomeService>();
}

var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "driver" }));
// Ready = required W6 durability configuration present. Without
// ConnectionStrings:DriverDatabase no authoritative reservation can
// execute, so ready is truthfully NOT READY (503); this dials nothing
// (config presence only, no DB/Redis connection at startup).
app.MapGet("/health/ready", () => driverDbConfigured
    ? Results.Ok(new { status = "ready", service = "driver" })
    : Results.Json(new { status = "not-ready", service = "driver", reason = "missing-required:DriverDatabase" }, statusCode: 503));
app.MapGet("/info", () => Results.Ok(new { service = "driver", status = "foundation" }));

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
