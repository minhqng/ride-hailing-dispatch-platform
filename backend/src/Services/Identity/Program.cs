// Identity foundation host. Production account/role/token behavior is not
// delivered; a Development-only demo issuer is available behind an explicit
// configuration flag (see docs/identity-demo.md).
using Identity;
using RideHailing.Security;

var builder = WebApplication.CreateBuilder(args);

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
// Required even when the demo is disabled so UseAuthorization is always valid.
builder.Services.AddAuthorization();

var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "identity" }));
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready", service = "identity" }));
app.MapGet("/info", () => Results.Ok(new
{
    service = "identity",
    status = "foundation",
    identityMode = demoEnabled ? "development-demo-only" : "foundation"
}));

if (developmentIdentity is not null)
    app.MapDevelopmentIdentityEndpoints();

app.Run();

// Visible to Identity.Tests for WebApplicationFactory smoke tests.
public partial class Program;
