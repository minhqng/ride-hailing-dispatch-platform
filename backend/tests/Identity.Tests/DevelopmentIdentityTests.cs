using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Identity.Tests;

/// <summary>
/// Development-only identity demo contract. These tests use an in-process host
/// only: no Docker, database or broker is required. They deliberately exercise
/// the configured demo issuer, not a production identity provider.
/// </summary>
public sealed class DevelopmentIdentityTests
{
    private const string Issuer = "identity-demo-test-issuer";
    private const string Audience = "identity-demo-test-api";
    private const string SigningKey = "identity-demo-test-signing-key-at-least-32-bytes";
    private const string DemoPassword = "identity-demo-test-password";

    private sealed record LoginBody(string AccountId, string Role, string SessionToken, DateTime ExpiresAt);
    private sealed record SessionBody(string AccountId, string Role, DateTime? ExpiresAt);
    private sealed record ErrorBody(string Code, string Message);

    private static WebApplicationFactory<Program> CreateFactory(
        bool enabled = true, string environment = "Development") =>
        new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment(environment);
            builder.UseSetting("Authentication:Issuer", Issuer);
            builder.UseSetting("Authentication:Audience", Audience);
            builder.UseSetting("Authentication:SigningKey", SigningKey);
            builder.UseSetting("Identity:DevelopmentDemo:Enabled", enabled ? "true" : "false");
            builder.UseSetting("Identity:DevelopmentDemo:DemoPassword", DemoPassword);
            builder.UseSetting("Identity:DevelopmentDemo:Accounts:0:AccountId", "rider-demo");
            builder.UseSetting("Identity:DevelopmentDemo:Accounts:0:Role", "Rider");
            builder.UseSetting("Identity:DevelopmentDemo:Accounts:1:AccountId", "driver-demo");
            builder.UseSetting("Identity:DevelopmentDemo:Accounts:1:Role", "Driver");
        });

    private static Task<HttpResponseMessage> LoginAsync(HttpClient client, string accountId,
        string password = DemoPassword) =>
        client.PostAsJsonAsync("/auth/demo/login", new { accountIdentifier = accountId, password });

    [Fact]
    public async Task Login_IssuesConfiguredRoleAndVerifiableDemoToken()
    {
        await using var factory = CreateFactory();
        var client = factory.CreateClient();

        var response = await LoginAsync(client, "driver-demo");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<LoginBody>();
        Assert.NotNull(body);
        Assert.Equal("driver-demo", body.AccountId);
        Assert.Equal("Driver", body.Role);
        Assert.False(string.IsNullOrWhiteSpace(body.SessionToken));
        Assert.True(body.ExpiresAt > DateTime.UtcNow);

        var parsed = new JwtSecurityTokenHandler().ReadJwtToken(body.SessionToken);
        Assert.Equal(Issuer, parsed.Issuer);
        Assert.Equal(Audience, Assert.Single(parsed.Audiences));
        Assert.Equal("driver-demo", parsed.Claims.Single(c => c.Type == "sub").Value);
        Assert.Equal("Driver", parsed.Claims.Single(c => c.Type == "role").Value);
        Assert.False(string.IsNullOrWhiteSpace(parsed.Claims.Single(c => c.Type == "jti").Value));
    }

    [Theory]
    [InlineData("rider-demo", "wrong-password")]
    [InlineData("unknown-account", DemoPassword)]
    [InlineData("", DemoPassword)]
    public async Task Login_RejectsUnknownAccountOrWrongPassword(string accountId, string password)
    {
        await using var factory = CreateFactory();
        var client = factory.CreateClient();

        var response = await LoginAsync(client, accountId, password);

        Assert.True(response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.BadRequest);
        if (response.StatusCode == HttpStatusCode.Unauthorized)
        {
            var error = await response.Content.ReadFromJsonAsync<ErrorBody>();
            Assert.Equal("INVALID_CREDENTIALS", error?.Code);
        }
    }

    [Fact]
    public async Task Session_ReturnsCurrentDemoIdentity_AndLogoutRevokesTheToken()
    {
        await using var factory = CreateFactory();
        var client = factory.CreateClient();
        var login = await LoginAsync(client, "rider-demo");
        var loginBody = await login.Content.ReadFromJsonAsync<LoginBody>();
        Assert.NotNull(loginBody);

        using var sessionRequest = new HttpRequestMessage(HttpMethod.Get, "/auth/demo/session");
        sessionRequest.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", loginBody.SessionToken);
        var session = await client.SendAsync(sessionRequest);
        Assert.Equal(HttpStatusCode.OK, session.StatusCode);
        var sessionBody = await session.Content.ReadFromJsonAsync<SessionBody>();
        Assert.Equal("rider-demo", sessionBody?.AccountId);
        Assert.Equal("Rider", sessionBody?.Role);

        using var logoutRequest = new HttpRequestMessage(HttpMethod.Post, "/auth/demo/logout");
        logoutRequest.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", loginBody.SessionToken);
        var logout = await client.SendAsync(logoutRequest);
        Assert.Equal(HttpStatusCode.NoContent, logout.StatusCode);

        using var afterLogoutRequest = new HttpRequestMessage(HttpMethod.Get, "/auth/demo/session");
        afterLogoutRequest.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", loginBody.SessionToken);
        var afterLogout = await client.SendAsync(afterLogoutRequest);
        Assert.Equal(HttpStatusCode.Unauthorized, afterLogout.StatusCode);
        Assert.Equal("UNAUTHENTICATED",
            (await afterLogout.Content.ReadFromJsonAsync<ErrorBody>())?.Code);
    }

    [Fact]
    public async Task Session_WithoutToken_IsUnauthorized()
    {
        await using var factory = CreateFactory();
        var client = factory.CreateClient();

        var response = await client.GetAsync("/auth/demo/session");

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }

    [Fact]
    public async Task DemoRoutes_AreNotMappedWhenFlagIsDisabled()
    {
        await using var factory = CreateFactory(enabled: false);
        var client = factory.CreateClient();

        var response = await LoginAsync(client, "rider-demo");

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }

    [Fact]
    public async Task DemoRoutes_AreNotMappedOutsideDevelopment()
    {
        await using var factory = CreateFactory(environment: "Production");
        var client = factory.CreateClient();

        var response = await LoginAsync(client, "rider-demo");

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }
}
