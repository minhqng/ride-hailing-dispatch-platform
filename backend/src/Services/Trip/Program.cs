// Trip Slice-2 host: Slice-1 domain authority + CreateRide correctness
// boundary (authenticated Rider, idempotent atomic create, one-active-Rider
// DB enforcement, snapshot/error semantics). Integration side effects
// use durable service-owned intents when Messaging:Enabled is configured.
using Microsoft.AspNetCore.Authorization;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Api;
using Trip.Messaging;
using Trip.Application;
using Trip.Application.Scheduling;
using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;
using RideHailing.Messaging;
using RideHailing.Security;

var builder = WebApplication.CreateBuilder(args);

// Mobile roles and service subjects come from validated bearer claims.
// Missing issuer/key configuration remains fail-closed; credential issuance
// and runtime provisioning are owned by Identity.
//
// Authorization failures keep the stable error envelope through
// RideAuthResultHandler (401/403 with code + RetryDirective, no internals).
builder.Services.AddConfiguredRideBearer(builder.Configuration);
builder.Services.AddAuthorizationBuilder().AddPolicy(
    "Rider", policy => policy.RequireAuthenticatedUser().RequireRole(RiderIdentity.RiderRole))
    // Approved Driver only. DriverService/MatchingService policies remain
    // service-principal based and are deliberately not part of this gate.
    .AddPolicy("Driver", policy => policy.RequireAuthenticatedUser()
        .RequireRole(DriverIdentity.DriverRole)
        .RequireAssertion(c => DriverApproval.IsApproved(c.User)))
    .AddPolicy("DriverService", RuntimeAuthentication.ServicePolicy(builder.Configuration, "DriverService"))
    .AddPolicy("MatchingService", RuntimeAuthentication.ServicePolicy(builder.Configuration, "MatchingService"));
builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "DriverAuthority");
builder.Services.AddAuthorityClient(builder.Configuration, builder.Environment, "DriverReplacementEvidence");
builder.Services.AddSingleton<DriverAuthorityClient>();
builder.Services.AddSingleton<IDriverReplacementEvidence, HttpDriverReplacementEvidence>();
builder.Services.AddScoped<TripReplacementAuthorityService>();
builder.Services.AddScoped<TripCandidateStartAuthorityService>();
builder.Services.AddScoped<TripDriverDispatch>();
if (builder.Configuration.GetValue<bool>("DriverRuntime:RecoveryEnabled"))
    builder.Services.AddHostedService<TripDriverRecovery>();
builder.Services.AddSingleton<IAuthorizationMiddlewareResultHandler, RideAuthResultHandler>();

// Ordinary matching admission is opt-in. Trips created while it is disabled
// receive no matching command; the deployment must enable it on both Trip and
// Matching together, with the MatchingService subject configured here.
var matchingAdmission = builder.Configuration.GetSection("MatchingAdmission")
    .Get<TripMatchingAdmissionOptions>() ?? new();
builder.Services.AddSingleton(matchingAdmission);
if (matchingAdmission.Enabled &&
    string.IsNullOrWhiteSpace(builder.Configuration["ServiceIdentity:MatchingServiceSubject"]))
    throw new InvalidOperationException(
        "MatchingAdmission:Enabled requires ServiceIdentity:MatchingServiceSubject.");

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

// Trip-scoped chat: persistence lives in TripDbContext, the flood guard is a
// process-local sliding window (pilot only; no distributed rate limiting).
builder.Services.AddSingleton<TripChatRateLimiter>();
builder.Services.AddScoped<TripChatService>();

// Server-owned pricing engine: versioned table + Valhalla route metrics with
// a bounded 2 s timeout and cache. Production fails closed with
// ROUTE_UNAVAILABLE unless the explicit straight-line override is enabled.
var pricingOptions = builder.Configuration
    .GetSection(PricingOptions.SectionName).Get<PricingOptions>() ?? new PricingOptions();
pricingOptions.Validate();
builder.Services.AddSingleton(pricingOptions);
builder.Services.AddMemoryCache();
builder.Services.AddHttpClient<ValhallaRouteClient>((sp, client) =>
{
    var options = sp.GetRequiredService<PricingOptions>();
    if (!string.IsNullOrWhiteSpace(options.ValhallaBaseUrl))
    {
        client.BaseAddress = new Uri(options.ValhallaBaseUrl.TrimEnd('/') + "/");
    }

    client.Timeout = TimeSpan.FromSeconds(options.RouteTimeoutSeconds);
});
builder.Services.AddScoped<IRouteMetricsProvider>(sp => new RouteMetricsProvider(
    sp.GetRequiredService<ValhallaRouteClient>(),
    sp.GetRequiredService<Microsoft.Extensions.Caching.Memory.IMemoryCache>(),
    pricingOptions,
    builder.Environment.IsDevelopment(),
    sp.GetRequiredService<ILogger<RouteMetricsProvider>>()));
builder.Services.AddScoped<TripPricingService>();

// Rider membership is Trip-owned: rolling completed+paid stats resolve the
// tier, one row persists overrides/computed tier, and config seeds rider-demo
// as GOLD for the demo. No HTTP input can set the tier.
var membershipOptions = builder.Configuration
    .GetSection(MembershipOptions.SectionName).Get<MembershipOptions>() ?? new MembershipOptions();
membershipOptions.Validate();
builder.Services.AddSingleton(membershipOptions);
builder.Services.AddScoped<MembershipService>();

// Internal mock PSP. Default-deny: the ride endpoints keep their stable
// SANDBOX_DISABLED answer and the anonymous HTML pages stay closed unless the
// deployment explicitly enables the sandbox and provides an HMAC secret.
var sandboxPaymentOptions = builder.Configuration
    .GetSection(SandboxPaymentOptions.SectionName).Get<SandboxPaymentOptions>()
    ?? new SandboxPaymentOptions();
if (sandboxPaymentOptions.Enabled && string.IsNullOrWhiteSpace(sandboxPaymentOptions.Secret))
    throw new InvalidOperationException(
        "Payment:Sandbox:Enabled requires Payment:Sandbox:Secret.");
builder.Services.AddSingleton(sandboxPaymentOptions);

// Authenticated SSE snapshot stream. The clock and poll cadence are singleton
// seams so tests can drive deterministic time; the source is scoped because it
// projects through the request-owned TripDbContext.
builder.Services.AddSingleton(TripSnapshotStreamOptions.Default);
builder.Services.AddSingleton<ITripStreamClock, SystemTripStreamClock>();
builder.Services.AddScoped<ITripSnapshotStreamSource, TripSnapshotStreamSource>();

// Shared server-owned offer window. Validated once at startup so Trip and
// Driver cannot silently deploy different values (default 30 s, 1..300 s).
var driverOfferPolicy = new DriverOfferPolicy(DriverOfferTtl.Resolve(builder.Configuration));
builder.Services.AddSingleton(driverOfferPolicy);
builder.Services.AddScoped<IDriverOfferAuthority, DriverOfferAuthority>();

builder.Services.AddScoped<CommittedRideReader>();
builder.Services.AddScoped<CreateRideHandler>();
builder.Services.AddScoped<RecordDriverReservationHandler>();
builder.Services.AddScoped<CancelTripHandler>();
builder.Services.AddScoped<RescueTripHandler>();
builder.Services.AddDataProtection();
builder.Services.AddSingleton<PickupPinProtector>();
builder.Services.AddScoped<PickupChallengeService>();

// Scheduled rides: a Rider stores future ride intent; the opt-in worker
// creates the real Trip through CreateRideHandler at the scheduled time with
// fresh server pricing. Endpoints exist even when the worker is disabled.
var schedulingOptions = builder.Configuration
    .GetSection(ScheduledRideOptions.SectionName).Get<ScheduledRideOptions>()
    ?? new ScheduledRideOptions();
schedulingOptions.Validate();
builder.Services.AddSingleton(schedulingOptions);
builder.Services.AddScoped<IScheduledRideStore, ScheduledRideStore>();
builder.Services.AddScoped<ScheduledRideService>();
builder.Services.AddScoped<ScheduledRideDispatcher>();
builder.Services.AddScoped<IScheduledRideTripCreator, ScheduledRideTripCreator>();
if (schedulingOptions.Enabled)
{
    if (string.IsNullOrWhiteSpace(tripConnection))
    {
        throw new InvalidOperationException(
            "Scheduling:Enabled requires ConnectionStrings:TripDatabase.");
    }

    builder.Services.AddHostedService<ScheduledRideWorker>();
}

// Cancellation cleanup executor. Opt-in: without
// Cleanup:Enabled nothing background starts at all. With Enable but no
// configured transport the worker runs and keeps every obligation pending
// with visible diagnostics. The authenticated Driver adapter uses durable
// exact-reservation commands. Legacy cleanup adapters remain Development-only;
// Payment Saga coordination uses the existing durable message transport.
builder.Services.Configure<TripCleanupExecutorOptions>(builder.Configuration.GetSection("Cleanup"));
var cleanupOptions = builder.Configuration.GetSection("Cleanup").Get<TripCleanupExecutorOptions>() ?? new();
if (cleanupOptions.Enabled)
{
    if (string.IsNullOrWhiteSpace(tripConnection))
        throw new InvalidOperationException("Cleanup executor requires ConnectionStrings:TripDatabase.");
    builder.Services.AddSingleton(NpgsqlDataSource.Create(tripConnection));
    if (!string.IsNullOrWhiteSpace(builder.Configuration["DriverAuthority:BaseUrl"]) &&
        !string.IsNullOrWhiteSpace(builder.Configuration["DriverAuthority:BearerToken"]))
        builder.Services.AddSingleton<IDriverReleaseAuthority, RuntimeDriverReleaseAuthority>();
    else if (builder.Environment.IsDevelopment() && !string.IsNullOrWhiteSpace(cleanupOptions.DriverBaseUrl))
    {
        builder.Services.AddHttpClient<HttpDriverReleaseAuthority>((_, client) =>
        {
            client.BaseAddress = new Uri(cleanupOptions.DriverBaseUrl!);
            if (!string.IsNullOrWhiteSpace(cleanupOptions.DriverBearerToken))
                client.DefaultRequestHeaders.Authorization = new(
                    "Bearer", cleanupOptions.DriverBearerToken);
        });
        builder.Services.AddSingleton<IDriverReleaseAuthority>(services =>
            services.GetRequiredService<HttpDriverReleaseAuthority>());
    }
    if (builder.Environment.IsDevelopment() && !string.IsNullOrWhiteSpace(cleanupOptions.PaymentBaseUrl))
    {
        builder.Services.AddHttpClient<HttpPaymentVoidAuthority>((_, client) =>
            client.BaseAddress = new Uri(cleanupOptions.PaymentBaseUrl!));
        builder.Services.AddSingleton<IPaymentVoidAuthority>(services =>
            services.GetRequiredService<HttpPaymentVoidAuthority>());
    }
    builder.Services.AddHostedService<TripCleanupExecutor>();
}

// Additive abandoned-offer sweeper. It starts only when Trip has its own
// database and the authenticated Driver authority are both configured; an
// explicit `DriverOfferSweeper:Enabled=true` without them is a deployment
// error, never a silent no-op. Unset defaults to on when prerequisites exist.
builder.Services.Configure<DriverOfferSweeperOptions>(
    builder.Configuration.GetSection("DriverOfferSweeper"));
var driverOfferSweeperSetting = builder.Configuration["DriverOfferSweeper:Enabled"];
var driverOfferSweeperEnabled =
    !bool.TryParse(driverOfferSweeperSetting, out var driverOfferSweeperFlag) || driverOfferSweeperFlag;
var driverOfferAuthorityConfigured =
    !string.IsNullOrWhiteSpace(builder.Configuration["DriverAuthority:BaseUrl"]) &&
    !string.IsNullOrWhiteSpace(builder.Configuration["DriverAuthority:BearerToken"]);
var driverOfferSweeperRegistered = false;
if (driverOfferSweeperEnabled)
{
    if (!string.IsNullOrWhiteSpace(tripConnection) && driverOfferAuthorityConfigured)
    {
        builder.Services.AddHostedService<DriverOfferExpirySweeper>();
        driverOfferSweeperRegistered = true;
    }
    else if (string.Equals(driverOfferSweeperSetting, "true", StringComparison.OrdinalIgnoreCase))
    {
        throw new InvalidOperationException(
            "DriverOfferSweeper:Enabled requires ConnectionStrings:TripDatabase and DriverAuthority:BaseUrl/BearerToken.");
    }
}

builder.Services.AddScoped<TripMessageHandler>();
var messagingEnabled = builder.Configuration.GetValue<bool>("Messaging:Enabled");
if (messagingEnabled)
{
    builder.Services.AddSingleton<TripMessageWorker>();
    builder.Services.AddHostedService(sp => sp.GetRequiredService<TripMessageWorker>());
}
// Replacement transport is default-deny. When explicitly enabled, every
// required dependency must fail deployment at startup, never on the first
// message: the Matching subject, Driver readback URL/token and Trip database.
var replacementEnabled = builder.Configuration.GetValue<bool>("ReplacementTransport:Enabled");
if (replacementEnabled)
{
    if (string.IsNullOrWhiteSpace(tripConnection))
        throw new InvalidOperationException(
            "ReplacementTransport:Enabled requires ConnectionStrings:TripDatabase.");
    AuthorityHttpClient.Validate(builder.Configuration, builder.Environment, "DriverReplacementEvidence");
    if (string.IsNullOrWhiteSpace(builder.Configuration["ServiceIdentity:MatchingServiceSubject"]))
        throw new InvalidOperationException(
            "ReplacementTransport:Enabled requires ServiceIdentity:MatchingServiceSubject.");
}
var app = builder.Build();

if (driverOfferSweeperEnabled && !driverOfferSweeperRegistered)
    app.Logger.LogWarning(
        "Driver offer expiry sweeper not started: ConnectionStrings:TripDatabase and DriverAuthority:BaseUrl/BearerToken are required.");

// docs/05A §16 A-W12-02: counters are process-global and the three gauges read
// Trip's own PostgreSQL schema, so bind them to the built host exactly once.
// No hosted service is needed: observable gauges are pulled by the exporter.
TripTelemetry.RegisterMetrics(app.Services);

// Explicit, opt-in deployment migration step. Trip's message worker also
// migrates on connect, but the cleanup executor is a separate hosted service
// and must never observe a pre-migration schema. Off by default outside the
// isolated integration profile.
if (builder.Configuration.GetValue<bool>("DatabaseMigrate:OnStartup"))
{
    if (string.IsNullOrWhiteSpace(tripConnection))
        throw new InvalidOperationException("DatabaseMigrate:OnStartup requires ConnectionStrings:TripDatabase.");
    using var migrationScope = app.Services.CreateScope();
    migrationScope.ServiceProvider.GetRequiredService<TripDbContext>().Database.Migrate();
}

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "trip" }));
app.MapGet("/health/ready", () => messagingEnabled && !app.Services.GetRequiredService<TripMessageWorker>().IsReady
    ? Results.StatusCode(503) : Results.Ok(new { status = "ready", service = "trip" }));
app.MapGet("/info", () => Results.Ok(new { service = "trip", status = "foundation" }));

app.MapTripEndpoints();
app.MapScheduledRideEndpoints();
app.MapTripChatEndpoints();
app.MapTripRealtimeEndpoints();
app.MapRiderProductEndpoints();
app.MapDriverLocationEndpoints();
app.MapDriverProfileEndpoints();
app.MapDriverRatingSummaryEndpoints();
app.MapDriverEarningsEndpoints();
app.MapMembershipEndpoints();
app.MapPricingEndpoints();
app.MapRideQuoteEndpoints();
app.MapDriverTripEndpoints();
app.MapDriverCashCollectionEndpoints();
app.MapCashCollectedEndpoints();
app.MapPickupChallengeEndpoints();
app.MapSandboxPaymentEndpoints();
// The rescue command is gated by the same decision that maps the replacement
// authority endpoint: without a replacement consumer the command would move a
// live Trip to RECOVERING with no way to open the next round
// (DEC-W11-REPLACEMENT-TRANSPORT §6, default deny on both sides).
app.MapDriverRideEndpoints(replacementEnabled);
app.MapDriverOfferEndpoints();
app.MapTripCandidateStartEndpoints();
// Both sides must be explicitly enabled: Matching installs the consumer and
// authority adapter; Trip exposes the precheck. The durable admission is
// still written on rescue, so enabling later only affects new commands.
if (replacementEnabled)
    app.MapTripReplacementEndpoints();

app.Run();

// Visible to Trip.Tests for WebApplicationFactory tests.
public partial class Program;
