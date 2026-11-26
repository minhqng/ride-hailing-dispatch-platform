// Matching foundation host. Round/Stage/Attempt and Redis projection arrive with Member B (W04+).
// W03 (B-W03-02/B-W03-06): boundary + owned-DB/Redis config + Driver client shell + health only.
// W05 Slice 1 (B-W05-01/03): derived Redis discovery + versioned server policy (pure computation,
// no durability, no reservation).
// W05 Slice 2: Matching-owned PostgreSQL durability (round + frozen snapshot + READY ledger).
// W07 U1: Matching-local durable attempt-state foundation (READY→IN_FLIGHT,
// IN_FLIGHT→UNKNOWN, dual gating, ordered progression, restart inspection).
// Driver-independent: no Driver HTTP, no Trip writes, no transport/worker.
// Durable matching execution REQUIRES the Matching database: the host registers
// the full durable-readiness graph (context, clock, discovery, application
// service) only when a Matching-owned connection string is configured
// (ConnectionStrings:MatchingDatabase), and /health/ready reports NOT READY
// without it. /health/live stays green for process bootstrap either way.
// (Deviation note: Trip/Driver foundation hosts keep readiness green without
// a database because no foundation capability requires one yet; Slice 2 is
// the first capability whose execution is impossible without its database,
// so its readiness must say so.) No auto-migration at startup: tests migrate
// explicitly; deployment migration strategy belongs to repository/platform
// conventions.
using Matching.Api;
using Matching.Application;
using Matching.Messaging;
using MemberB.Outbox;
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
// B-W12-02/03: Matching spans/metrics. Messaging carries correlation through
// the durable intake/outbox path; HTTP instrumentation keeps W3C trace context
// across the authenticated Trip/Driver authority calls.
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
// Mobile read edge: bearer validation is configuration-driven and fail-closed.
// No issuer/key means no principal, never a synthetic identity. The explicit
// Rider policy keeps the nearby projection unavailable to Driver/service
// callers even when the host is started without authentication settings.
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
    // Single shared adapter instance serves both the concrete Slice-1 type
    // and the narrow Slice-2 discovery seam.
    builder.Services.AddSingleton<ICandidateDiscoverySource>(sp => sp.GetRequiredService<CandidateDiscoveryAdapter>());
    // Scoped application service: per-operation state only, fresh
    // DbContexts per call; all dependencies are singletons so no
    // scoped-into-singleton violation. Resolvable only when the required
    // Matching database is configured — never falsely usable without it.
    builder.Services.AddScoped<MatchingRoundService>();
    // W7 U1 local claim/uncertainty/recovery primitive. Driver-independent,
    // no network I/O, no background worker. Same DB-gate as the round
    // service: unresolvable without ConnectionStrings:MatchingDatabase.
    // Uses the shared TimeProvider singleton for updated_at.
    builder.Services.AddScoped<MatchingAttemptClaimService>();
    builder.Services.AddScoped<MatchingReservationExecutionService>();
    builder.Services.AddScoped<ProgressiveMatchingService>();
    // B-W12-M01: read-only diagnostic view. No assignment authority.
    builder.Services.AddScoped<MatchingRecoveryDiagnostics>();
}
// Ordinary matching is opt-in and default-deny. Enabling it starts the real
// intake consumer, the restart-safe round executor and the authenticated
// Trip/Driver authority transports; none of them is reachable by a Rider.
var ordinaryOptions = builder.Configuration.GetSection("Matching:Ordinary").Get<MatchingOrdinaryOptions>()
    ?? new MatchingOrdinaryOptions();
ordinaryOptions.Validate();
var ordinaryEnabled = ordinaryOptions.Enabled;
var messagingEnabled = builder.Configuration.GetValue<bool>("Messaging:Enabled");
builder.Services.AddSingleton(ordinaryOptions);
// Shared by both outbound authority adapters; readiness reports a 401/403 or
// transport failure after the first call instead of staying silently green.
builder.Services.AddSingleton<MatchingAuthorityHealth>();
// B-W12-04: process-local, fail-fast circuit breaker. Always registered so the
// authority adapter resolves deterministically; it only gates outbound calls.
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

// W11 replacement transport is opt-in and default-deny. Trip's authority is
// only a precheck; the assignment fence remains Matching's local round
// admission plus Trip OCC.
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

// One registration owns the choice: replacement mode gets the real authority,
// default-deny gets the denial-only intake. Registration order cannot silently
// swap the consumer's authority.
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
// B-W05-03: server-side policy only. Validated at startup so bad static
// config fails deployment, never random per-request calls.
var matchingPolicy = MatchingPolicy.FromEnvironment();
matchingPolicy.ThrowIfInvalid();
builder.Services.AddSingleton(matchingPolicy);
var progressivePolicy = builder.Configuration.GetSection("Matching:Progressive").Get<ProgressiveMatchingPolicy>()
    ?? ProgressiveMatchingPolicy.Default;
progressivePolicy.ThrowIfInvalid();
builder.Services.AddSingleton(progressivePolicy);
// One reusable process-level multiplexer owned by Matching (W4 lifecycle pattern:
// created on first use, AbortOnConnectFail=false so health stays green when Redis
// is down; discovery failure degrades, never blocks). No Driver reference.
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
// Read-only nearby projection over the same GEO key. No DB dependency and no
// write path: this cannot affect round execution or reservation dispatch.
builder.Services.AddSingleton<INearbyDriverSource, RedisNearbyDriverSource>();
builder.Services.AddHttpClient<DriverApiClient>(c =>
{
    // PROVISIONAL (B-W03-02): env name + default URL need C review.
    // Exact endpoint paths are executable detail, not frozen by 00–04.
    var baseUrl = Environment.GetEnvironmentVariable("DRIVER_BASE_URL") ?? "http://driver:8080";
    c.BaseAddress = new Uri(baseUrl);
});
builder.AddMatchingIsolatedRelay(matchingDbConfigured);
var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();

// Explicit, opt-in deployment migration step. Off by default; the isolated
// integration profile enables it so hosted consumers never start against a
// pre-migration schema.
if (builder.Configuration.GetValue<bool>("DatabaseMigrate:OnStartup"))
{
    if (!matchingDbConfigured)
        throw new InvalidOperationException("DatabaseMigrate:OnStartup requires ConnectionStrings:MatchingDatabase.");
    using var migrationScope = app.Services.CreateScope();
    migrationScope.ServiceProvider.GetRequiredService<MatchingDbContext>().Database.Migrate();
}

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "matching" }));
// Ready = required W5 durability configuration present. Without
// ConnectionStrings:MatchingDatabase no durable round can execute, so ready
// is truthfully NOT READY (503); this dials nothing (config presence only,
// no DB/Redis connection at startup).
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
// Privacy-limited Rider read model; see docs/MATCHING-REALTIME.md. SSE
// invalidation is deliberately deferred there because Matching cannot prove
// trip participation without crossing the Trip ownership boundary.
app.MapNearbyDrivers();

// B-W12-M01 debug/demo diagnostics: durable Matching ledger only, never
// assignment authority. Development-only like the other /dev routes; the
// Rider/Driver screen remains D-owned.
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
