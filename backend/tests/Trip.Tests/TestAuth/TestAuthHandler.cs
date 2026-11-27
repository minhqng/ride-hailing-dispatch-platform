using System.Security.Claims;
using System.Text.Encodings.Web;
using Microsoft.AspNetCore.Authentication;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;

namespace Trip.Tests.TestAuth;

// Test-only authentication scheme for WebApplicationFactory tests. Injects
// the canonical claims shape the production RiderIdentity adapter consumes:
//
//   subject : NameIdentifier + "sub"
//   role    : Role + "role" (e.g. "Rider", "Driver")
//
// The client selects the principal per request via headers:
//
//   X-Test-Sub  : rider/driver subject (absent -> unauthenticated)
//   X-Test-Role : role value (absent -> authenticated without role)
//
// Lives under tests/ and is registered ONLY via WithWebHostBuilder in test
// hosts. Production Program never references this type.
public sealed class TestAuthHandler : AuthenticationHandler<AuthenticationSchemeOptions>
{
    public new const string Scheme = "TestRide";

    public TestAuthHandler(
        IOptionsMonitor<AuthenticationSchemeOptions> options,
        ILoggerFactory logger,
        UrlEncoder encoder)
        : base(options, logger, encoder)
    {
    }

    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        var sub = Request.Headers["X-Test-Sub"].FirstOrDefault();
        if (string.IsNullOrWhiteSpace(sub))
        {
            return Task.FromResult(AuthenticateResult.NoResult());
        }

        var role = Request.Headers["X-Test-Role"].FirstOrDefault();
        var claims = new List<Claim>
        {
            new(ClaimTypes.NameIdentifier, sub),
            new("sub", sub),
        };
        if (!string.IsNullOrWhiteSpace(role))
        {
            claims.Add(new Claim(ClaimTypes.Role, role));
            claims.Add(new Claim("role", role));
            if (role == "Driver")
            {
                // Production Identity always emits driverApproved; default the
                // test principal to approved and let a test opt out.
                var approved = Request.Headers["X-Test-Driver-Approved"].FirstOrDefault() ?? "true";
                claims.Add(new Claim("driverApproved", approved));
            }
        }

        var principal = new ClaimsPrincipal(new ClaimsIdentity(claims, Scheme));
        return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, Scheme)));
    }
}
