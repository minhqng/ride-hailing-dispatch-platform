using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Security.Claims;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.Tokens;
using RideHailing.Security;

namespace Security.Tests;

public sealed class BearerBaselineTests
{
    private const string TestKey = "fixture-only-signing-key-with-32-bytes-minimum";

    [Theory]
    [InlineData("missing", HttpStatusCode.Unauthorized)]
    [InlineData("expired", HttpStatusCode.Unauthorized)]
    [InlineData("tampered", HttpStatusCode.Unauthorized)]
    [InlineData("wrong-role", HttpStatusCode.Forbidden)]
    [InlineData("wrong-issuer", HttpStatusCode.Unauthorized)]
    [InlineData("wrong-audience", HttpStatusCode.Unauthorized)]
    [InlineData("missing-subject", HttpStatusCode.Unauthorized)]
    [InlineData("blank-subject", HttpStatusCode.Unauthorized)]
    [InlineData("duplicate-subject", HttpStatusCode.Unauthorized)]
    [InlineData("future", HttpStatusCode.Unauthorized)]
    [InlineData("no-expiration", HttpStatusCode.Unauthorized)]
    [InlineData("unsigned", HttpStatusCode.Unauthorized)]
    [InlineData("valid", HttpStatusCode.OK)]
    public async Task Protected_route_enforces_token_and_role(string scenario, HttpStatusCode expected)
    {
        var builder = WebApplication.CreateBuilder();
        builder.WebHost.UseTestServer();
        builder.Services.AddRideBearer("fixture-issuer", "fixture-api", TestKey);
        await using var app = builder.Build();
        app.UseAuthentication();
        app.UseAuthorization();
        app.MapGet("/rider", () => "ok").RequireAuthorization("Rider");
        app.MapGet("/driver", () => "ok").RequireAuthorization("Driver");
        app.MapGet("/admin", () => "ok").RequireAuthorization("Admin");
        await app.StartAsync();
        using var client = app.GetTestClient();
        if (scenario != "missing")
        {
            var now = DateTime.UtcNow;
            var claims = new List<Claim> { new("role", scenario == "wrong-role" ? "Driver" : "Rider") };
            if (scenario != "missing-subject")
                claims.Add(new Claim("sub", scenario == "blank-subject" ? " " : "test-user"));
            if (scenario == "duplicate-subject") claims.Add(new Claim("sub", "other-user"));
            var token = new JwtSecurityToken(
                issuer: scenario == "wrong-issuer" ? "other" : "fixture-issuer",
                audience: scenario == "wrong-audience" ? "other" : "fixture-api",
                claims: claims,
                notBefore: scenario == "future" ? now.AddMinutes(1) : now.AddMinutes(-10),
                expires: scenario == "no-expiration" ? null : scenario == "expired" ? now.AddMinutes(-1) : now.AddMinutes(5),
                signingCredentials: scenario == "unsigned" ? null : new SigningCredentials(new SymmetricSecurityKey(Encoding.UTF8.GetBytes(
                    scenario == "tampered" ? "wrong-fixture-key-with-32-bytes-minimum" : TestKey)), SecurityAlgorithms.HmacSha256));
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", new JwtSecurityTokenHandler().WriteToken(token));
        }
        Assert.Equal(expected, (await client.GetAsync("/rider")).StatusCode);
        if (scenario == "valid")
        {
            Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync("/driver")).StatusCode);
            Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync("/admin")).StatusCode);
        }
    }
}
