// Identity host. The production account/credential slice is opt-in through
// Identity:Production:Enabled and requires external secrets. The Development
// demo remains a separate, explicit flag (see docs/identity-demo.md).
using Identity;
using Identity.Infrastructure.Persistence;
using Microsoft.AspNetCore.RateLimiting;
using Microsoft.EntityFrameworkCore;
using RideHailing.Security;
using System.Threading.RateLimiting;

var builder = WebApplication.CreateBuilder(args);

var productionEnabled = builder.Configuration.GetValue<bool>(
    $"{IdentityProductionOptions.SectionName}:Enabled");
IdentityProductionOptions? productionIdentity = null;
if (productionEnabled)
{
    productionIdentity = IdentityProductionOptions.FromConfiguration(builder.Configuration);
    builder.Services.AddSingleton(productionIdentity);
    builder.Services.AddSingleton<IdentityPasswordHasher>();
    builder.Services.AddSingleton<IdentityTokenService>();
    builder.Services.AddSingleton(new MfaSecretProtector(productionIdentity.MfaEncryptionKey));
}

// Identity-owned persistence. The connection string is read at startup; the
// context is always registered so test hosts can replace its options. Without
// a connection string, production startup fails closed below.
var identityConnection = builder.Configuration.GetConnectionString(
    IdentityDbContext.ConnectionStringName);
if (!string.IsNullOrWhiteSpace(identityConnection))
{
    builder.Services.AddDbContext<IdentityDbContext>(options => options.UseNpgsql(identityConnection));
}
else
{
    builder.Services.AddDbContext<IdentityDbContext>(static _ => { });
}

if (productionEnabled && string.IsNullOrWhiteSpace(identityConnection))
    throw new InvalidOperationException(
        "Identity:Production:Enabled requires ConnectionStrings:IdentityDatabase.");

// Development-only: routes exist only when the host is Development AND the
// demo flag is enabled. Configuration errors fail startup instead of silently
// issuing unverifiable tokens.
var demoEnabled = builder.Environment.IsDevelopment() &&
    builder.Configuration.GetValue<bool>($"{DevelopmentIdentityOptions.SectionName}:Enabled");
DevelopmentIdentityOptions? developmentIdentity = null;
if (demoEnabled)
{
    developmentIdentity = DevelopmentIdentityOptions.FromConfiguration(builder.Configuration);
    builder.Services.AddSingleton(developmentIdentity);
    builder.Services.AddSingleton<DevelopmentSessionStore>();
}
builder.Services.AddConfiguredRideBearer(builder.Configuration);
// Required even when both modes are disabled so UseAuthorization is valid.
builder.Services.AddAuthorization();

// Public registration is unauthenticated; a per-IP fixed window keeps a
// single caller from creating unbounded accounts. Login lockout is enforced
// separately per account+IP by LoginAttemptLimiter.
builder.Services.AddRateLimiter(options =>
{
    options.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
    options.AddPolicy("auth-register", http =>
        RateLimitPartition.GetFixedWindowLimiter(
            http.Connection.RemoteIpAddress?.ToString() ?? "unknown",
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 10,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0,
                AutoReplenishment = true
            }));
    options.OnRejected = (context, _) =>
    {
        context.HttpContext.Response.ContentType = "application/json";
        return new ValueTask(context.HttpContext.Response.WriteAsJsonAsync(new
        {
            code = "RATE_LIMITED",
            message = "Too many requests. Try again later."
        }));
    };
});
if (productionEnabled)
    builder.Services.AddSingleton<LoginAttemptLimiter>();

var app = builder.Build();

// Explicit, opt-in deployment migration step. Off by default so a host does
// not unexpectedly mutate a shared database during a rolling rollout.
if (builder.Configuration.GetValue<bool>("Identity:Database:MigrateOnStartup"))
{
    if (string.IsNullOrWhiteSpace(identityConnection))
        throw new InvalidOperationException(
            "Identity:Database:MigrateOnStartup requires ConnectionStrings:IdentityDatabase.");
    using var migrationScope = app.Services.CreateScope();
    migrationScope.ServiceProvider.GetRequiredService<IdentityDbContext>().Database.Migrate();
}

app.UseRateLimiter();
app.UseAuthentication();
app.UseAuthorization();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "identity" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "identity" }));
app.MapGet("/info", () => Results.Ok(new
{
    service = "identity",
    status = productionEnabled ? "production-slice" : "foundation",
    identityMode = productionEnabled ? "production-slice" : "foundation"
}));

if (developmentIdentity is not null)
    app.MapDevelopmentIdentityEndpoints();

if (productionIdentity is not null)
    app.MapProductionIdentityEndpoints(productionIdentity);

app.Run();

// Visible to Identity.Tests for WebApplicationFactory smoke tests.
public partial class Program;
