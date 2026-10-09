using System.Net;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Driver.Tests;

// Foundation smoke tests: the deployable boots and serves its health
// contract. W6 doctrine (W5/platform): /health/live stays green for process
// bootstrap; /health/ready truthfully reports the required DriverDatabase
// configuration (503 without it). Full composition proofs with a configured
// database live in DriverHostTests.
public sealed class HealthTests : IClassFixture<WebApplicationFactory<Program>>
{
    private readonly HttpClient _client;

    public HealthTests(WebApplicationFactory<Program> factory)
    {
        _client = factory.CreateClient();
    }

    [Fact]
    public async Task Live_Returns200()
    {
        var response = await _client.GetAsync("/health/live");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task Ready_WithoutDbConfig_Returns503()
    {
        // Default factory has no ConnectionStrings:DriverDatabase, so the
        // W6 reservation capability is truthfully NOT READY — never falsely
        // claimed usable without its database.
        var response = await _client.GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
    }
}
