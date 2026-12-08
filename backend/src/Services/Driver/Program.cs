// Driver host: authenticated lifecycle/state ingress backed by the Driver
// PostgreSQL authority. Redis is a derived GEO/status projection only.
using Driver.Api;
using Driver.Application;
using Driver.Messaging;
using MemberB.Outbox;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Authorization;
using Microsoft.EntityFrameworkCore;
using OpenTelemetry.Metrics;
using OpenTelemetry.Resources;
using OpenTelemetry.Trace;
using StackExchange.Redis;
using RideHailing.Messaging;
using RideHailing.Security;

var builder = WebApplication.CreateBuilder(args);
// Same shared current-offer window as Trip. Invalid/out-of-range values fail
// deployment instead of silently diverging from Trip's expiry projection.
DriverOfferTtl.ValidateAtStartup(builder.Configuration);
// B-W12-01: Driver authority spans/metrics. The Messaging source carries
// correlation across durable Outbox transitions; HTTP instrumentation keeps
// W3C trace context across the authenticated Driver boundary.
builder.Services.AddOpenTelemetry()
    .ConfigureResource(resource => resource.AddService("ride-hailing-driver"))
    .WithTracing(tracing =>
    {
        tracing.AddAspNetCoreInstrumentation().AddHttpClientInstrumentation()
            .AddSource(DriverTelemetry.Name, "RideHailing.Messaging");
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
            tracing.AddOtlpExporter();
    })
    .WithMetrics(metrics =>
    {
        metrics.AddMeter(DriverTelemetry.Name, "RideHailing.Messaging");
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
            metrics.AddOtlpExporter();
    });
builder.Services.AddSingleton(new DriverDbOptions());
// Endpoints require the authenticated Driver role. Production supplies no
// fake issuer, hard-coded user, or magic development header; test hosts add
// their test-only scheme in ConfigureTestServices.
builder.Services.AddConfiguredRideBearer(builder.Configuration);
builder.Services.AddAuthorizationBuilder()
    // Approved Driver only. Internal TripService/MatchingService policies stay
    // service-principal based and are deliberately not part of this gate.
    .AddPolicy("Driver", policy => policy.RequireAuthenticatedUser()
        .RequireRole(DriverIdentity.DriverRole)
        .RequireAssertion(c => DriverApproval.IsApproved(c.User)))
    .AddPolicy("TripService", RuntimeAuthentication.ServicePolicy(builder.Configuration, "TripService"))
    .AddPolicy("MatchingService", RuntimeAuthentication.ServicePolicy(builder.Configuration, "MatchingService"))
    .AddPolicy("ReservationEvidenceReader", policy => policy.RequireAuthenticatedUser()
        .RequireAssertion(c => RuntimeAuthentication.IsService(c.User, builder.Configuration, "TripService") ||
            RuntimeAuthentication.IsService(c.User, builder.Configuration, "MatchingService")));
builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "TripAuthority");
// Development proof role only; production service identity is not approved yet.
if (builder.Environment.IsDevelopment())
    builder.Services.AddAuthorizationBuilder().AddPolicy("CleanupExecutor",
        policy => policy.RequireAuthenticatedUser().RequireRole(DriverIdentity.CleanupExecutorRole));
builder.Services.AddSingleton<IAuthorizationMiddlewareResultHandler, DriverAuthResultHandler>();
// Ordinary matching reservation is opt-in; the explicit flag makes the
// service-identity prerequisite a startup failure, never a silent 403 loop.
if (builder.Configuration.GetValue<bool>("MatchingReservation:Enabled") &&
    string.IsNullOrWhiteSpace(builder.Configuration["ServiceIdentity:MatchingServiceSubject"]))
    throw new InvalidOperationException(
        "MatchingReservation:Enabled requires ServiceIdentity:MatchingServiceSubject.");

// Redis is only a rebuildable projection. Connection establishment is lazy
// so lifecycle authority is never replaced by Redis when it is unavailable.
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

// The lifecycle/reservation authority only exists when its Driver-owned
// database is configured. /health/live remains process-only; /health/ready
// truthfully reports missing authority configuration without dialing it.
var driverConnection = builder.Configuration.GetConnectionString(DriverDbContext.ConnectionStringName);
var driverDbConfigured = !string.IsNullOrWhiteSpace(driverConnection);
// These operations still require configured options; HTTP checks that boundary
// before resolving them. This also permits per-host replacement of DB options.
builder.Services.AddScoped(sp => new DriverSessionRecoveryService(
    sp.GetRequiredService<DbContextOptions<DriverDbContext>>(),
    sp.GetRequiredService<TimeProvider>(), sp.GetRequiredService<DriverProjectionUpdater>()));
builder.Services.AddScoped(sp => new DriverLocationIngressService(
    sp.GetRequiredService<DbContextOptions<DriverDbContext>>(),
    sp.GetRequiredService<DriverProjectionUpdater>(), sp.GetRequiredService<TimeProvider>()));
if (driverDbConfigured)
{
    builder.Services.AddDbContext<DriverDbContext>(options => options.UseNpgsql(driverConnection));
    builder.Services.AddSingleton<TimeProvider>(TimeProvider.System);

    // Redis is a rebuildable derived projection: after a Redis restart or
    // flush the candidate GEO set can be empty while PostgreSQL still says
    // AVAILABLE, which makes matching silently see no candidates. Rebuild the
    // disagreeing rows from authoritative state on startup and periodically.
    builder.Services.AddHostedService<DriverProjectionRepairService>();

    // Status projection never invents coordinates: non-AVAILABLE transitions
    // remove GEO, while release/completion to AVAILABLE re-indexes the last
    // authoritative position at the new revision (bounded by matching
    // freshness). Scoped because the projection reads that position from the
    // Driver database.
    builder.Services.AddScoped<IDriverReservationProjection, RedisDriverReservationProjection>();

    // Scoped services each use the same Driver-owned persistence boundary;
    // no service writes another service database.
    builder.Services.AddScoped<ReserveDriverService>();
    builder.Services.AddScoped<ReleaseDriverService>();
    builder.Services.AddSingleton<ITripLifecycleAuthority, HttpTripLifecycleAuthority>();
    builder.Services.AddScoped<AcceptDriverTripService>();
    builder.Services.AddScoped<MarkTripStartedService>();
    builder.Services.AddScoped<MarkTripCompletedService>();
    builder.Services.AddScoped<GoOfflineService>();
    builder.Services.AddScoped<GoOnlineService>();
    builder.Services.AddScoped<DriverStateReader>();
    builder.Services.AddScoped<QueryReservationOutcomeService>();
    builder.Services.AddScoped<QueryDriverOperationsService>();
}

builder.AddDriverIsolatedRelay(driverDbConfigured);
// OFF unless deployment owners explicitly provision and authorize this route.
if (builder.Configuration.GetValue<bool>("DriverFactRelay:Enabled"))
{
    if (builder.Configuration.GetValue<bool>("IsolatedOutboxRelay:Enabled"))
        throw new InvalidOperationException("Business and isolated sink relays cannot share delivery acknowledgements.");
    if (!driverDbConfigured) throw new InvalidOperationException("Driver fact relay requires DriverDatabase.");
    builder.Services.AddSingleton<DriverFactRelayHealth>();
    builder.Services.AddHostedService<DriverFactWorker>();
}
var app = builder.Build();

// Explicit, opt-in deployment migration step. Off by default so a production
// host never mutates schema implicitly; the integration profile turns it on
// because Driver has no auto-migration hosted service.
if (builder.Configuration.GetValue<bool>("DatabaseMigrate:OnStartup"))
{
    using var migrationScope = app.Services.CreateScope();
    migrationScope.ServiceProvider.GetRequiredService<DriverDbContext>().Database.Migrate();
}

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "driver" }));
app.MapGet("/health/ready", () =>
{
    if (app.Services.GetService<IsolatedRelayHealth>() is { Ready: false })
        return Results.Json(new { status = "not-ready", service = "driver", reason = "isolated-relay-degraded" }, statusCode: 503);
    if (!driverDbConfigured)
        return Results.Json(new { status = "not-ready", service = "driver", reason = "missing-required:DriverDatabase" }, statusCode: 503);
    if (builder.Configuration.GetValue<bool>("DriverFactRelay:Enabled") &&
        app.Services.GetService<DriverFactRelayHealth>() is { Connected: false })
        return Results.Json(new { status = "not-ready", service = "driver", reason = "fact-relay-not-connected" }, statusCode: 503);
    return Results.Ok(new { status = "ready", service = "driver" });
});
app.MapGet("/info", () => Results.Ok(new { service = "driver", status = "foundation" }));

app.MapDriverEndpoints();
app.MapDriverRuntimeEndpoints();

app.Run();

// Visible to Driver.Tests for WebApplicationFactory smoke tests.
public partial class Program;
