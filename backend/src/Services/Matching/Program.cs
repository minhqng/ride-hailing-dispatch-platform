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
using Matching.Application;
using Matching.Messaging;
using MemberB.Outbox;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Security;
using StackExchange.Redis;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton(new MatchingDbOptions());
var matchingConnection = builder.Configuration.GetConnectionString(MatchingDbContext.ConnectionStringName);
var matchingDbConfigured = !string.IsNullOrWhiteSpace(matchingConnection);
if (matchingDbConfigured)
{
    builder.Services.AddDbContext<MatchingDbContext>(options => options.UseNpgsql(matchingConnection));
    // Production clock for the single frozen evaluatedAt read per round.
    builder.Services.AddSingleton<TimeProvider>(TimeProvider.System);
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
}
// Explicitly disabled until authenticated Driver transport and Trip permission
// are integrated. DRIVER_BASE_URL cannot enable reservation side effects.
builder.Services.AddSingleton<IDriverReservationAuthority, UnavailableDriverReservationAuthority>();
builder.Services.AddSingleton<ICandidateStartGate, UnavailableCandidateStartGate>();

// W11 replacement transport is opt-in and default-deny. Enabling it requires
// the durable Matching database plus authenticated Trip and Driver readback
// endpoints. Trip's authority is still only a precheck; the assignment fence
// remains Matching's local round admission plus Trip OCC.
var replacementEnabled = builder.Configuration.GetValue<bool>("Matching:ReplacementAuthority:Enabled");
if (replacementEnabled)
{
    if (!matchingDbConfigured)
        throw new InvalidOperationException("Matching replacement transport requires ConnectionStrings:MatchingDatabase.");
    RequireAuthority(builder.Configuration, builder.Environment, "TripReplacementAuthority");
    RequireAuthority(builder.Configuration, builder.Environment, "DriverReservationAuthority");
    builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "TripReplacementAuthority");
    builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "DriverReservationAuthority");
    builder.Services.AddSingleton<IDriverReservationAuthority, HttpDriverReservationAuthority>();
    builder.Services.AddSingleton<ITripReplacementAuthority, HttpTripReplacementAuthority>();
    builder.Services.AddSingleton<RescueCleanupObserver>();
    builder.Services.AddScoped<MatchingReplacementHandler>();
    builder.Services.AddSingleton<MatchingReplacementHealth>();
    builder.Services.AddHostedService<MatchingReplacementWorker>();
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
builder.Services.AddHttpClient<DriverApiClient>(c =>
{
    // PROVISIONAL (B-W03-02): env name + default URL need C review.
    // Exact endpoint paths are executable detail, not frozen by 00–04.
    var baseUrl = Environment.GetEnvironmentVariable("DRIVER_BASE_URL") ?? "http://driver:8080";
    c.BaseAddress = new Uri(baseUrl);
});
builder.AddMatchingIsolatedRelay(matchingDbConfigured);
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "matching" }));
// Ready = required W5 durability configuration present. Without
// ConnectionStrings:MatchingDatabase no durable round can execute, so ready
// is truthfully NOT READY (503); this dials nothing (config presence only,
// no DB/Redis connection at startup).
app.MapGet("/health/ready", () => app.Services.GetService<IsolatedRelayHealth>() is { Ready: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "isolated-relay-degraded" }, statusCode: 503)
    : replacementEnabled && app.Services.GetService<MatchingReplacementHealth>() is { Connected: false }
    ? Results.Json(new { status = "not-ready", service = "matching", reason = "replacement-transport-degraded" }, statusCode: 503)
    : matchingDbConfigured
    ? Results.Ok(new { status = "ready", service = "matching" })
    : Results.Json(new { status = "not-ready", service = "matching", reason = "missing-required:MatchingDatabase" }, statusCode: 503));
app.MapGet("/info", () => Results.Ok(new { service = "matching", status = "foundation" }));

app.Run();

// Visible to Matching.Tests for WebApplicationFactory smoke tests.
public partial class Program;
