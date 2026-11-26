using System.Diagnostics;
using System.Net;
using System.Text.Json;
using Gateway;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Authorization.Infrastructure;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

namespace Gateway.Tests;

public sealed class RoutingEndpointTests
{
    private const string RouteBody =
        """{"locations":[{"lat":21.0287,"lon":105.8524},{"lat":21.0313,"lon":105.8128}],"costing":"auto","units":"kilometers","language":"vi-VN"}""";

    private const string MatrixBody =
        """{"sources":[{"lat":21.0245,"lon":105.8490}],"targets":[{"lat":21.0287,"lon":105.8524}],"costing":"auto","units":"kilometers"}""";

    private const string TraceBody =
        """{"shape":[{"lat":21.0287,"lon":105.8524},{"lat":21.0260,"lon":105.8490}],"costing":"auto","shape_match":"map_snap"}""";

    [Fact]
    public async Task Route_ForwardsPathBodyAndStatus()
    {
        var fake = new FakeValhallaHandler { ResponseBody = """{"trip":{"summary":{"length":4.913}}}""" };
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal(fake.ResponseBody, await response.Content.ReadAsStringAsync());
        var request = Assert.Single(fake.Requests);
        Assert.Equal("/route", request.Path);
        Assert.Equal(RouteBody, request.Body);
    }

    [Fact]
    public async Task Matrix_ForwardsToSourcesToTargets()
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/sources_to_targets", MatrixBody));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("/sources_to_targets", Assert.Single(fake.Requests).Path);
    }

    [Fact]
    public async Task TraceRoute_ForwardsAndIsNeverCached()
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var first = await client.SendAsync(RoutingTestHost.JsonPost("/routing/trace_route", TraceBody));
        using var second = await client.SendAsync(RoutingTestHost.JsonPost("/routing/trace_route", TraceBody));

        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        Assert.Equal(HttpStatusCode.OK, second.StatusCode);
        Assert.Equal(2, fake.Requests.Count);
        Assert.All(fake.Requests, request => Assert.Equal("/trace_route", request.Path));
    }

    [Fact]
    public async Task Valhalla400_IsPassedThroughUnchanged()
    {
        var fake = new FakeValhallaHandler
        {
            Status = HttpStatusCode.BadRequest,
            ResponseBody = """{"error_code":120,"error":"Unknown costing"}"""
        };
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal(fake.ResponseBody, await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Valhalla500_BecomesStableEnvelope()
    {
        var fake = new FakeValhallaHandler
        {
            Status = HttpStatusCode.InternalServerError,
            ResponseBody = """{"upstream_detail":"must not leak"}"""
        };
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/sources_to_targets", MatrixBody));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("ROUTING_UPSTREAM_ERROR", json.RootElement.GetProperty("code").GetString());
        Assert.Equal("RETRY_WITH_BACKOFF", json.RootElement.GetProperty("retryDirective").GetString());
        Assert.DoesNotContain("upstream_detail", json.RootElement.GetRawText());
    }

    [Fact]
    public async Task Timeout_BecomesStableEnvelope()
    {
        var fake = new FakeValhallaHandler { Delay = TimeSpan.FromSeconds(5) };
        using var factory = RoutingTestHost.Create(fake, timeoutSeconds: "0.2");
        using var client = factory.CreateClient();
        var clock = Stopwatch.StartNew();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody));
        clock.Stop();

        Assert.Equal(HttpStatusCode.GatewayTimeout, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("ROUTING_TIMEOUT", json.RootElement.GetProperty("code").GetString());
        Assert.True(clock.Elapsed < TimeSpan.FromSeconds(3), $"timeout took {clock.Elapsed}");
    }

    [Fact]
    public async Task TransportFailure_BecomesStableEnvelope()
    {
        var fake = new FakeValhallaHandler { Failure = new HttpRequestException("connection refused") };
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("ROUTING_UNAVAILABLE", json.RootElement.GetProperty("code").GetString());
    }

    [Fact]
    public async Task RouteCache_HitsForEquivalentCoordinatesAndCosting()
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();
        const string equivalent =
            """{ "units":"kilometers", "language":"vi-VN", "costing":"AUTO", "locations":[{"lon":105.852400001,"lat":21.028700001},{"lon":105.8128,"lat":21.0313}] }""";

        using var first = await client.SendAsync(RoutingTestHost.JsonPost("/routing/route", RouteBody));
        using var second = await client.SendAsync(RoutingTestHost.JsonPost("/routing/route", equivalent));
        using var differentCosting = await client.SendAsync(RoutingTestHost.JsonPost(
            "/routing/route", RouteBody.Replace("\"auto\"", "\"bicycle\"")));

        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        Assert.Equal(HttpStatusCode.OK, second.StatusCode);
        Assert.Equal(HttpStatusCode.OK, differentCosting.StatusCode);
        Assert.Equal(2, fake.Requests.Count);
    }

    [Fact]
    public async Task MatrixCache_HitsForRepeatedRequest()
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var first = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/sources_to_targets", MatrixBody));
        using var second = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/sources_to_targets", MatrixBody));

        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        Assert.Equal(HttpStatusCode.OK, second.StatusCode);
        Assert.Single(fake.Requests);
    }

    [Theory]
    [InlineData(null, null, HttpStatusCode.Unauthorized)]
    [InlineData("rider-2", null, HttpStatusCode.Forbidden)]
    [InlineData("admin-1", "Admin", HttpStatusCode.Forbidden)]
    public async Task Auth_RejectsAnonymousOrUnauthorizedRole(
        string? sub, string? role, HttpStatusCode expected)
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody, sub, role));

        Assert.Equal(expected, response.StatusCode);
        Assert.Empty(fake.Requests);
    }

    [Theory]
    [InlineData("Rider")]
    [InlineData("Driver")]
    public async Task Auth_AllowsRiderAndDriver(string role)
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody, "subject-" + role, role));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Single(fake.Requests);
    }

    [Fact]
    public async Task RoutingEndpoints_RequireTheRoutingClientPolicy()
    {
        var fake = new FakeValhallaHandler();
        using var factory = RoutingTestHost.Create(fake);
        using var _ = factory.CreateClient();

        var endpoints = factory.Services.GetRequiredService<EndpointDataSource>().Endpoints
            .OfType<RouteEndpoint>()
            .Where(e => e.RoutePattern.RawText is
                "/routing/route" or "/routing/sources_to_targets" or "/routing/trace_route")
            .ToArray();

        Assert.Equal(3, endpoints.Length);
        Assert.All(endpoints, endpoint =>
            Assert.Contains(endpoint.Metadata.GetOrderedMetadata<IAuthorizeData>(),
                data => data.Policy == RoutingRoutes.ClientPolicy));

        var policy = await factory.Services.GetRequiredService<IAuthorizationPolicyProvider>()
            .GetPolicyAsync(RoutingRoutes.ClientPolicy);
        Assert.NotNull(policy);
        var roles = Assert.Single(policy.Requirements.OfType<RolesAuthorizationRequirement>());
        Assert.Equal(new[] { "Driver", "Rider" }, roles.AllowedRoles.OrderBy(x => x).ToArray());
    }

    [Fact]
    public async Task MissingValhallaConfiguration_FailsClosed()
    {
        var fake = new FakeValhallaHandler();
        using var factory = new Microsoft.AspNetCore.Mvc.Testing.WebApplicationFactory<Program>()
            .WithWebHostBuilder(builder =>
            {
                builder.UseEnvironment("Development");
                builder.ConfigureAppConfiguration((_, config) =>
                    config.AddInMemoryCollection(new Dictionary<string, string?>
                    {
                        ["Routing:ValhallaBaseUrl"] = ""
                    }));
                builder.ConfigureTestServices(services =>
                {
                    services.AddAuthentication(TestAuthHandler.Scheme)
                        .AddScheme<Microsoft.AspNetCore.Authentication.AuthenticationSchemeOptions,
                            TestAuthHandler>(TestAuthHandler.Scheme, null);
                });
            });
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            RoutingTestHost.JsonPost("/routing/route", RouteBody));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("ROUTING_NOT_CONFIGURED", json.RootElement.GetProperty("code").GetString());
        Assert.Empty(fake.Requests);
    }
}
