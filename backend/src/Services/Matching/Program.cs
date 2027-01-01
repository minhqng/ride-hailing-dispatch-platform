// Matching service host. Durable matching requires the Matching database: the durable
// readiness graph (context, clock, discovery, application services) is registered only when
// ConnectionStrings:MatchingDatabase is configured, and /health/ready reports NOT READY without
// it. /health/live stays green either way. No auto-migration at startup.
using Matching.Api;
using Matching.Application;
using Matching.Messaging;
using DriverMatchingRelay;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Authorization;
using Microsoft.EntityFrameworkCore;
using OpenTelemetry.Metrics;
using OpenTelemetry.Resources;
using OpenTelemetry.Trace;
using RideHailing.Security;
using StackExchange.Redis;

var builder = WebApplication.CreateBuilder(args);
// Matching spans/metrics. Messaging carries correlation through the durable intake/outbox path;
// HTTP instrumentation keeps W3C trace context across the Trip/Driver authority calls.
builder.Services.AddOpenTelemetry()
    .ConfigureResource(resource => resource.AddService("ride-hailing-matching"))
    .WithTracing(tracing =>
    {
        tracing.AddAspNetCoreInstrumentation().AddHttpClientInstrumentation()
            .AddSource(MatchingTelemetry.Name, "RideHailing.Messaging");
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
            tracing.AddOtlpExporter();
    })
    .WithMetrics(metrics =>
    {
        metrics.AddMeter(MatchingTelemetry.Name, "RideHailing.Messaging");
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
            metrics.AddOtlpExporter();
    });
builder.Services.AddSingleton(new MatchingDbOptions());
// Mobile read edge: bearer validation is configuration-driven and fail-closed. No issuer/key
// means no principal. The Rider policy keeps the nearby projection unavailable to Driver and
// service callers.
builder.Services.AddConfiguredRideBearer(builder.Configuration);
builder.Services.AddAuthorizationBuilder()
    .AddPolicy("Rider", policy => policy.RequireAuthenticatedUser().RequireRole("Rider"));
builder.Services.AddSingleton<IAuthorizationMiddlewareResultHandler, MatchingAuthResultHandler>();
builder.Services.AddSingleton<TimeProvider>(TimeProvider.System);
var matchingConnection = builder.Configuration.GetConnectionString(MatchingDbContext.ConnectionStringName);
var matchingDbConfigured = !string.IsNullOrWhiteSpace(matchingConnection);
if (matchingDbConfigured)
{
    builder.Services.AddDbContext<MatchingDbContext>(options => options.UseNpgsql(matchingConnection));
    // One shared adapter instance serves both the concrete type and the discovery seam.
    builder.Services.AddSingleton<ICandidateDiscoverySource>(sp => sp.GetRequiredService<CandidateDiscoveryAdapter>());
    // Scoped application service: per-operation state only, fresh DbContexts per call.
    // Resolvable only when the Matching database is configured.
    builder.Services.AddScoped<MatchingRoundService>();
    // Local claim/uncertainty/recovery primitive: no network I/O, no background worker. Same
    // database gate as the round service.
    builder.Services.AddScoped<MatchingAttemptClaimService>();
    builder.Services.AddScoped<MatchingReservationExecutionService>();
    builder.Services.AddScoped<ProgressiveMatchingService>();
    // Read-only diagnostic view; no assignment authority.
    builder.Services.AddScoped<MatchingRecoveryDiagnostics>();
}
// Ordinary matching is opt-in and default-deny. Enabling it starts the intake consumer, the
// restart-safe round executor and the authenticated Trip/Driver authority transports.
var ordinaryOptions = builder.Configuration.GetSection("Matching:Ordinary").Get<MatchingOrdinaryOptions>()
    ?? new MatchingOrdinaryOptions();
ordinaryOptions.Validate();
var ordinaryEnabled = ordinaryOptions.Enabled;
var messagingEnabled = builder.Configuration.GetValue<bool>("Messaging:Enabled");
builder.Services.AddSingleton(ordinaryOptions);
// Shared by both outbound authority adapters; readiness reports a 401/403 or transport failure
// after the first call.
builder.Services.AddSingleton<MatchingAuthorityHealth>();
// Process-local, fail-fast circuit breaker; it only gates outbound calls.
builder.Services.AddSingleton(new DriverAuthorityCircuitBreaker());
if (ordinaryEnabled)
{
    if (!matchingDbConfigured)
        throw new InvalidOperationException("Matching:Ordinary:Enabled requires ConnectionStrings:MatchingDatabase.");
    if (!messagingEnabled)
        throw new InvalidOperationException("Matching:Ordinary:Enabled requires Messaging:Enabled.");
    RequireAuthority(builder.Configuration, builder.Environment, "CandidateStartAuthority");
    RequireAuthority(builder.Configuration, builder.Environment, "DriverReservationAuthority");
}

// Replacement transport is opt-in and default-deny. Trip's authority is only a precheck; the
// assignment fence is Matching's local round admission plus Trip OCC.
var replacementEnabled = builder.Configuration.GetValue<bool>("Matching:ReplacementAuthority:Enabled");
if (replacementEnabled && !matchingDbConfigured)
    throw new InvalidOperationException("Matching replacement transport requires ConnectionStrings:MatchingDatabase.");

var driverTransportEnabled = replacementEnabled || ordinaryEnabled;
if (driverTransportEnabled)
{
    RequireAuthority(builder.Configuration, builder.Environment, "DriverReservationAuthority");
    builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "DriverReservationAuthority");
    builder.Services.AddSingleton<IDriverReservationAuthority, HttpDriverReservationAuthority>();
}
else builder.Services.AddSingleton<IDriverReservationAuthority, UnavailableDriverReservationAuthority>();

if (ordinaryEnabled)
{
    builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "CandidateStartAuthority");
    builder.Services.AddSingleton<ICandidateStartGate, HttpCandidateStartGate>();
    builder.Services.AddScoped<MatchingWorkflowRunner>();
    builder.Services.AddScoped<MatchingOrdinaryIntakeHandler>();
    builder.Services.AddSingleton<MatchingOrdinaryHealth>();
    builder.Services.AddHostedService<MatchingIntakeWorker>();
    builder.Services.AddHostedService<MatchingExecutionWorker>();
}
else builder.Services.AddSingleton<ICandidateStartGate, UnavailableCandidateStartGate>();

if (replacementEnabled)
{
    RequireAuthority(builder.Configuration, builder.Environment, "TripReplacementAuthority");
    builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "TripReplacementAuthority");
    builder.Services.AddSingleton<ITripReplacementAuthority, HttpTripReplacementAuthority>();
    builder.Services.AddSingleton<RescueCleanupObserver>();
    builder.Services.AddScoped<MatchingReplacementHandler>();
    builder.Services.AddSingleton<MatchingReplacementHealth>();
    builder.Services.AddHostedService<MatchingReplacementWorker>();
}

if (messagingEnabled)
{
    if (!matchingDbConfigured)
        throw new InvalidOperationException("Matching Messaging:Enabled requires ConnectionStrings:MatchingDatabase.");
    if (builder.Configuration.GetValue<bool>("IsolatedOutboxRelay:Enabled"))
        throw new InvalidOperationException("Business and isolated sink relays cannot share delivery acknowledgements.");
    // Fail startup on an invalid broker contract instead of retrying forever.
    _ = RideHailing.Messaging.RabbitBrokerSettings
        .FromConfiguration(builder.Configuration, builder.Environment.IsDevelopment());
    var delivery = new OutboxDeliveryOptions(10, TimeSpan.FromSeconds(30), TimeSpan.FromSeconds(5));
    delivery.Validate();
    builder.Services.AddSingleton(delivery);
    builder.Services.AddSingleton(sp => new MatchingOutboxStore(
        new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(builder.Configuration.GetConnectionString(MatchingDbContext.ConnectionStringName)).Options,
        sp.GetRequiredService<TimeProvider>(), delivery));
    builder.Services.AddSingleton<MatchingOutboxHealth>();
    builder.Services.AddHostedService<MatchingOutboxProductionWorker>();
    builder.Services.AddScoped<MatchingCancellationHandler>();
    builder.Services.AddSingleton<MatchingCancellationHealth>();
    builder.Services.AddHostedService<MatchingCancellationWorker>();
}

// Replacement mode gets the real authority; default-deny gets the denial-only intake. One
// registration owns the choice.
if (matchingDbConfigured)
{
    builder.Services.AddScoped(sp => replacementEnabled
        ? new RideRequestedIntakeService(
            sp.GetRequiredService<DbContextOptions<MatchingDbContext>>(),
            sp.GetRequiredService<ProgressiveMatchingPolicy>(),
            sp.GetRequiredService<TimeProvider>(),
            sp.GetRequiredService<ITripReplacementAuthority>(),
            sp.GetRequiredService<RescueCleanupObserver>())
        : new RideRequestedIntakeService(
            sp.GetRequiredService<DbContextOptions<MatchingDbContext>>(),
            sp.GetRequiredService<ProgressiveMatchingPolicy>(),
            sp.GetRequiredService<TimeProvider>()));
}

static void RequireAuthority(IConfiguration config, IHostEnvironment environment, string name)
    => AuthorityHttpClient.Validate(config, environment, name);
builder.Services.AddSingleton(new MatchingRedisOptions());
// Server-side policy only, validated at startup so bad config fails deployment.
var matchingPolicy = MatchingPolicy.FromEnvironment();
matchingPolicy.ThrowIfInvalid();
builder.Services.AddSingleton(matchingPolicy);
var progressivePolicy = builder.Configuration.GetSection("Matching:Progressive").Get<ProgressiveMatchingPolicy>()
    ?? ProgressiveMatchingPolicy.Default;
progressivePolicy.ThrowIfInvalid();
builder.Services.AddSingleton(progressivePolicy);
// One process-level Redis multiplexer, created on first use with AbortOnConnectFail=false so
// health stays green when Redis is down; discovery failure degrades, never blocks.
builder.Services.AddSingleton<IConnectionMultiplexer>(sp =>
{
    var options = sp.GetRequiredService<MatchingRedisOptions>();
    return ConnectionMultiplexer.Connect(new ConfigurationOptions
    {
        EndPoints = { $"{options.Host}:{options.Port}" },
        AbortOnConnectFail = false,
        ConnectTimeout = 2000,
    });
});
builder.Services.AddSingleton<CandidateDiscoveryAdapter>();
// Read-only nearby projection over the same GEO key; no DB dependency and no write path.
builder.Services.AddSingleton<INearbyDriverSource, RedisNearbyDriverSource>();
builder.Services.AddHttpClient<DriverApiClient>(c =>
{
    // Environment name and default URL for the Driver client.
    var baseUrl = Environment.GetEnvironmentVariable("DRIVER_BASE_URL") ?? "http://driver:8080";
    c.BaseAddress = new Uri(baseUrl);
});
builder.AddMatchingIsolatedRelay(matchingDbConfigured);
var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();

// Opt-in deployment migration step, off by default; the isolated integration profile enables
// it so hosted consumers never start against a pre-migration schema.
if (builder.Configuration.GetValue<bool>("DatabaseMigrate:OnStartup"))
{
    if (!matchingDbConfigured)
        throw new InvalidOperationException("DatabaseMigrate:OnStartup requires ConnectionStrings:MatchingDatabase.");
    using var migrationScope = app.Services.CreateScope();
    migrationScope.ServiceProvider.GetRequiredService<MatchingDbContext>().Database.Migrate();
}

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "matching" }));
// Ready means the durability configuration is present. Without
// ConnectionStrings:MatchingDatabase the service reports NOT READY (503); no connection is
// dialed at startup.
app.MapGet("/health/ready", () => app.Services.GetService<IsolatedRelayHealth>() is { Ready: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "isolated-relay-degraded" }, statusCode: 503)
    : ordinaryEnabled && app.Services.GetService<MatchingOrdinaryHealth>() is { Connected: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "ordinary-intake-degraded" }, statusCode: 503)
    : messagingEnabled && app.Services.GetService<MatchingOutboxHealth>() is { Connected: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "matching-outbox-degraded" }, statusCode: 503)
    : messagingEnabled && app.Services.GetService<MatchingCancellationHealth>() is { Connected: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "matching-cancellation-degraded" }, statusCode: 503)
    : driverTransportEnabled && app.Services.GetService<MatchingAuthorityHealth>() is { Healthy: false } authorityHealth
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "authority-degraded:" + authorityHealth.Reason }, statusCode: 503)
    : replacementEnabled && app.Services.GetService<MatchingReplacementHealth>() is { Connected: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "replacement-transport-degraded" }, statusCode: 503)
    : matchingDbConfigured
    ? Results.Ok(new { status = "ready", service = "matching" })
    : Results.Json(new { status = "not-ready", service = "matching", reason = "missing-required:MatchingDatabase" }, statusCode: 503));
app.MapGet("/info", () => Results.Ok(new { service = "matching", status = "foundation" }));
// Privacy-limited Rider read model. SSE invalidation is not offered because Matching cannot
// prove trip participation without crossing the Trip ownership boundary.
app.MapNearbyDrivers();

// Debug/demo diagnostics: durable Matching ledger only, never assignment authority.
// Development-only like the other /dev routes.
if (matchingDbConfigured && app.Environment.IsDevelopment())
{
    app.MapGet("/dev/matching/diagnostics/{tripId:guid}/{round:int}", async Task<IResult> (
        Guid tripId, int round, MatchingRecoveryDiagnostics diagnostics, CancellationToken ct) =>
    {
        var view = await diagnostics.InspectDetailedAsync(tripId, round, ct);
        return view is null ? Results.NotFound() : Results.Ok(view);
    }).WithName("DevelopmentMatchingDiagnostics");
}

app.Run();

// Visible to Matching.Tests for WebApplicationFactory smoke tests.
public partial class Program;
