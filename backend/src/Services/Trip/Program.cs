// Trip Slice-2 host: Slice-1 domain authority + CreateRide correctness
// boundary (authenticated Rider, idempotent atomic create, one-active-Rider
// DB enforcement, snapshot/error semantics). Integration side effects
// use durable service-owned intents when Messaging:Enabled is configured.
using Microsoft.AspNetCore.Authorization;
using Microsoft.EntityFrameworkCore;
using Trip.Api;
using Trip.Messaging;
using Trip.Application;
using Trip.Infrastructure.Persistence;

var builder = WebApplication.CreateBuilder(args);

// Authorization semantics are structurally production-correct: endpoints
// require the Rider role derived from auth context. No production
// authentication handler is registered here (AUTH_RUNTIME_DEPENDENCY: the
// Identity token mechanism is not on this stack yet); test hosts inject a
// test-only scheme per-host via ConfigureTestServices. No fake production
// issuer, hard-coded user or magic development header exists in this file.
//
// Authorization failures keep the stable error envelope through
// RideAuthResultHandler (401/403 with code + RetryDirective, no internals).
builder.Services.AddAuthentication();
builder.Services.AddAuthorizationBuilder()
    .AddPolicy("Rider", policy => policy.RequireAuthenticatedUser().RequireRole(RiderIdentity.RiderRole))
    .AddPolicy("Driver", policy => policy.RequireAuthenticatedUser().RequireRole(DriverIdentity.DriverRole));
builder.Services.AddSingleton<IAuthorizationMiddlewareResultHandler, RideAuthResultHandler>();

// Trip-owned persistence (W3 boundary: TripDbContext owns ONLY Trip schema).
// The connection string is read here, but the decision is resolve-time, not
// startup-branching: the context is ALWAYS registered so test hosts can
// replace its options per-host via ConfigureTestServices (no process-global
// environment mutation). Without ConnectionStrings:TripDatabase the context
// has no provider and business endpoints fail with 500 on use, while
// health/info stay green (unchanged W3 semantics).
var tripConnection = builder.Configuration.GetConnectionString(TripDbContext.ConnectionStringName);
if (!string.IsNullOrWhiteSpace(tripConnection))
{
    builder.Services.AddDbContext<TripDbContext>(options => options.UseNpgsql(tripConnection));
}
else
{
    builder.Services.AddDbContext<TripDbContext>(static _ => { });
}

builder.Services.AddScoped<TripRepository>();

// RHI-006 Ghost Replay repair: committed-only exception-path recheck reads
// through fresh contexts built from the same configured options (see
// CommittedRideReader). Scoped like the repository; no new lifetime,
// package, or configuration source.
builder.Services.AddScoped<CommittedRideReader>();
builder.Services.AddScoped<CreateRideHandler>();
builder.Services.AddScoped<RecordDriverReservationHandler>();
builder.Services.AddScoped<CancelTripHandler>();
builder.Services.AddScoped<RescueTripHandler>();

builder.Services.AddScoped<TripMessageHandler>();
var messagingEnabled = builder.Configuration.GetValue<bool>("Messaging:Enabled");
if (messagingEnabled)
{
    builder.Services.AddSingleton<TripMessageWorker>();
    builder.Services.AddHostedService(sp => sp.GetRequiredService<TripMessageWorker>());
}
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "trip" }));
app.MapGet("/health/ready", () => messagingEnabled && !app.Services.GetRequiredService<TripMessageWorker>().IsReady
    ? Results.StatusCode(503) : Results.Ok(new { status = "ready", service = "trip" }));
app.MapGet("/info", () => Results.Ok(new { service = "trip", status = "foundation" }));

app.MapTripEndpoints();
app.MapDriverRideEndpoints();

app.Run();

// Visible to Trip.Tests for WebApplicationFactory tests.
public partial class Program;
