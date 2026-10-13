// Driver W05 host: W04 domain/projection authority + authenticated Driver
// online/location seam (GoOnline/GoOffline/location ingress/state readback).
// Driver identity comes from auth context (Driver role); reservation/OCC
// fencing arrives W06/W07 and must reuse these guards, never bypass them.
using Driver.Api;
using Driver.Application;
using Driver.Infrastructure;
using Microsoft.AspNetCore.Authorization;
using StackExchange.Redis;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new DriverDbOptions());
// Authorization semantics mirror the Trip service: endpoints require the
// Driver role derived from auth context. No production authentication
// handler is registered here (AUTH_RUNTIME_DEPENDENCY); test hosts inject a
// test-only scheme per-host via ConfigureTestServices. No fake production
// issuer, hard-coded user or magic development header exists in this file.
builder.Services.AddAuthentication();
builder.Services.AddAuthorizationBuilder().AddPolicy(
    "Driver", policy => policy.RequireAuthenticatedUser().RequireRole(DriverIdentity.DriverRole));
builder.Services.AddSingleton<IAuthorizationMiddlewareResultHandler, DriverAuthResultHandler>();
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

app.MapDriverEndpoints();

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
