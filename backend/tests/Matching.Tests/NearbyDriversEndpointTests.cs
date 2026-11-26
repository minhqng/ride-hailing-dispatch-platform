using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Security.Claims;
using System.Text;
using System.Text.Json;
using Matching.Application;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.IdentityModel.Tokens;

namespace Matching.Tests;

// Auth presence + wire shape for the nearby read edge. Uses the real Program
// host with a deterministic in-memory source: no Redis, no Docker, no database.
public sealed class NearbyDriversEndpointTests
{
    private const string Issuer = "matching-nearby-tests";
    private const string Audience = "matching-nearby-tests-audience";
    private const string SigningKey = "nearby-tests-signing-key-0123456789abcdef";

    private static NearbyDiscoveryResult FourDrivers() =>
        new NearbyDiscoveryResult.Found(
            Enumerable.Range(0, 4)
                .Select(i => new NearbyDriverPoint($"secret-driver-{i}", 10.7620, 106.6820, 10))
                .ToList(),
            Truncated: false);

    private static (WebApplicationFactory<Program> Factory, FakeNearbyDriverSource Source) CreateFactory(
        NearbyDiscoveryResult outcome)
    {
        var source = new FakeNearbyDriverSource(outcome);
        var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseSetting("Authentication:Issuer", Issuer);
            builder.UseSetting("Authentication:Audience", Audience);
            builder.UseSetting("Authentication:SigningKey", SigningKey);
            builder.ConfigureTestServices(services =>
            {
                services.RemoveAll<INearbyDriverSource>();
                services.AddSingleton<INearbyDriverSource>(source);
            });
        });
        return (factory, source);
    }

    private static string Token(string role)
    {
        var claims = new[]
        {
            new Claim("sub", role == "Rider" ? "rider-1" : "driver-1"),
            new Claim("role", role),
        };
        var credentials = new SigningCredentials(
            new SymmetricSecurityKey(Encoding.UTF8.GetBytes(SigningKey)),
            SecurityAlgorithms.HmacSha256);
        var token = new JwtSecurityToken(
            Issuer,
            Audience,
            claims,
            notBefore: DateTime.UtcNow.AddMinutes(-1),
            expires: DateTime.UtcNow.AddMinutes(5),
            signingCredentials: credentials);
        return new JwtSecurityTokenHandler().WriteToken(token);
    }

    private static HttpClient ClientWithRole(WebApplicationFactory<Program> factory, string role)
    {
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token(role));
        return client;
    }

    [Fact]
    public async Task Nearby_WithoutToken_Returns401()
    {
        var (factory, source) = CreateFactory(FourDrivers());
        using var _ = factory;

        var response = await factory.CreateClient().GetAsync("/nearby-drivers?lat=10.7620&lon=106.6820");

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("UNAUTHENTICATED", document.RootElement.GetProperty("code").GetString());
        Assert.Equal(0, source.Calls);
    }

    [Fact]
    public async Task Nearby_WithoutAuthConfiguration_Returns401NotServerError()
    {
        // Fail-closed host: no issuer/audience/key is provisioned, so no
        // principal can exist and the policy must challenge with a stable 401.
        using var factory = new WebApplicationFactory<Program>();

        var response = await factory.CreateClient().GetAsync("/nearby-drivers?lat=10.7620&lon=106.6820");

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("UNAUTHENTICATED", document.RootElement.GetProperty("code").GetString());
    }

    [Fact]
    public async Task Nearby_WithDriverToken_Returns403()
    {
        var (factory, _) = CreateFactory(FourDrivers());
        using var __ = factory;

        var response = await ClientWithRole(factory, "Driver")
            .GetAsync("/nearby-drivers?lat=10.7620&lon=106.6820");

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
    }

    [Fact]
    public async Task Nearby_WithRiderToken_ReturnsPrivacyLimitedProjection()
    {
        var (factory, source) = CreateFactory(FourDrivers());
        using var _ = factory;

        var response = await ClientWithRole(factory, "Rider")
            .GetAsync("/nearby-drivers?lat=10.7620&lon=106.6820&radiusMeters=50&maxResults=999");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.True(response.Headers.CacheControl?.NoStore);
        Assert.Equal(1, source.Calls);

        var body = await response.Content.ReadAsStringAsync();
        Assert.False(body.Contains("secret-driver", StringComparison.OrdinalIgnoreCase));
        Assert.False(body.Contains("driverId", StringComparison.OrdinalIgnoreCase));

        using var document = JsonDocument.Parse(body);
        var root = document.RootElement;
        Assert.Equal(200d, root.GetProperty("radiusMeters").GetDouble());
        Assert.Equal("3-5", root.GetProperty("countBucket").GetString());
        Assert.True(root.GetProperty("hintOnly").GetBoolean());
        Assert.Equal(1, root.GetProperty("cells").GetArrayLength());
        Assert.Equal(4, root.GetProperty("cells")[0].GetProperty("count").GetInt32());
    }

    [Fact]
    public async Task Nearby_InvalidCoordinates_Returns400WithoutCallingSource()
    {
        var (factory, source) = CreateFactory(FourDrivers());
        using var _ = factory;

        var response = await ClientWithRole(factory, "Rider")
            .GetAsync("/nearby-drivers?lat=91&lon=106.6820");

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("INVALID_NEARBY_QUERY", document.RootElement.GetProperty("code").GetString());
        Assert.Equal(0, source.Calls);
    }

    [Fact]
    public async Task Nearby_DependencyFailure_Returns503()
    {
        var (factory, _) = CreateFactory(
            new NearbyDiscoveryResult.DependencyUnavailable("degraded:redis-timeout"));
        using var __ = factory;

        var response = await ClientWithRole(factory, "Rider")
            .GetAsync("/nearby-drivers?lat=10.7620&lon=106.6820");

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("DEPENDENCY_UNAVAILABLE", document.RootElement.GetProperty("code").GetString());
    }

    private sealed class FakeNearbyDriverSource(NearbyDiscoveryResult outcome) : INearbyDriverSource
    {
        public int Calls { get; private set; }

        public Task<NearbyDiscoveryResult> FindAsync(
            NearbyDriverQuery query,
            DateTime evaluatedAtUtc,
            CancellationToken ct = default)
        {
            Calls++;
            return Task.FromResult(outcome);
        }
    }
}
