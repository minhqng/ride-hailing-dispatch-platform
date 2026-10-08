using System.Net;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;

namespace Matching.Tests;

// Foundation smoke test WITHOUT required Matching database configuration:
// the process boots (live), but readiness truthfully reports NOT READY and
// the durable application graph is not falsely resolvable. With-config
// proofs live in MatchingHostTests (real host composition + Testcontainers).
public sealed class HealthTests : IClassFixture<WebApplicationFactory<Program>>
{
    private readonly WebApplicationFactory<Program> _factory;
    private readonly HttpClient _client;

    public HealthTests(WebApplicationFactory<Program> factory)
    {
        _factory = factory;
        _client = factory.CreateClient();
    }

    [Fact]
    public async Task Live_Returns200_WithoutDbConfig()
    {
        var response = await _client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task Ready_Returns503_WithoutDbConfig()
    {
        var response = await _client.GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var doc = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("not-ready", doc.RootElement.GetProperty("status").GetString());
        Assert.Equal("missing-required:MatchingDatabase", doc.RootElement.GetProperty("reason").GetString());
    }

    [Fact]
    public void DurableGraph_NotResolvable_WithoutDbConfig()
    {
        using var scope = _factory.Services.CreateScope();
        Assert.Throws<InvalidOperationException>(() =>
            scope.ServiceProvider.GetRequiredService<Matching.Application.MatchingRoundService>());
        Assert.Throws<InvalidOperationException>(() =>
            scope.ServiceProvider.GetRequiredService<Matching.Infrastructure.ICandidateDiscoverySource>());
    }
}
