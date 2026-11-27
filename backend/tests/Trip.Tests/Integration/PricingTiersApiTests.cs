using System.Net;
using System.Text.Json;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Trip.Application;
using Trip.Domain.Pricing;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP proofs for GET /pricing/tiers on the REAL Trip Program entrypoint.
// The endpoint is read-only: no database, destination or quote lock. Every
// number must come from the deployment-owned PricingTable, never a client or
// demo literal.
public sealed class PricingTiersApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripApiFactory _factory;

    public PricingTiersApiTests(TripApiFactory factory)
    {
        _factory = factory;
    }

    private HttpClient Client(string? subject, string? role = "Rider")
    {
        var client = _factory.CreateClient();
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response) =>
        JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task Rider_GetsTierSummary_WithExpectedShape()
    {
        using var client = Client("rider-pricing-" + Guid.NewGuid().ToString("N"));
        using var response = await client.GetAsync("/pricing/tiers");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);

        Assert.Equal(PricingTable.P1V1, Str(body, "tableVersion"));
        Assert.Equal("VND", Str(body, "currency"));
        Assert.Equal(PricingTable.HanoiRegion, Str(body, "region"));

        var tiers = body.GetProperty("tiers");
        Assert.Equal(JsonValueKind.Array, tiers.ValueKind);
        Assert.Equal(3, tiers.GetArrayLength());

        foreach (var tier in tiers.EnumerateArray())
        {
            Assert.False(string.IsNullOrWhiteSpace(Str(tier, "serviceTier")));
            Assert.Equal(JsonValueKind.Number, tier.GetProperty("minimumFareMinor").ValueKind);
            Assert.Equal(JsonValueKind.Number, tier.GetProperty("baseFareMinor").ValueKind);
            Assert.Equal(JsonValueKind.Number, tier.GetProperty("perKilometerMinor").ValueKind);
            Assert.Equal(JsonValueKind.Number, tier.GetProperty("perMinuteMinor").ValueKind);
            Assert.Equal(5, tier.EnumerateObject().Count());
        }
    }

    [Fact]
    public async Task TierValues_MatchTheServerOwnedPricingTable()
    {
        using var client = Client("rider-pricing-" + Guid.NewGuid().ToString("N"));
        using var response = await client.GetAsync("/pricing/tiers");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        var table = PricingTable.HanoiP1V1;

        Assert.Equal(table.Version, Str(body, "tableVersion"));
        Assert.Equal(table.Currency, Str(body, "currency"));
        Assert.Equal(table.Region, Str(body, "region"));

        var tiers = body.GetProperty("tiers").EnumerateArray()
            .ToDictionary(t => Str(t, "serviceTier"), t => t);

        Assert.Equal(table.Tiers.Count, tiers.Count);
        foreach (var (serviceTier, expected) in table.Tiers)
        {
            Assert.True(tiers.TryGetValue(serviceTier, out var actual),
                $"Missing tier '{serviceTier}' in /pricing/tiers.");
            Assert.Equal(expected.MinimumFareMinor,
                actual.GetProperty("minimumFareMinor").GetInt64());
            Assert.Equal(expected.BaseMinor,
                actual.GetProperty("baseFareMinor").GetInt64());
            Assert.Equal(expected.PerKilometerMinor,
                actual.GetProperty("perKilometerMinor").GetInt64());
            Assert.Equal(expected.PerMinuteMinor,
                actual.GetProperty("perMinuteMinor").GetInt64());
        }

        // Anchor the Rider Home "Từ ...đ" starting price to the table, not to
        // a demo/client constant.
        Assert.Equal(20_000,
            tiers[Trip.Domain.TripServiceTier.Motorbike]
                .GetProperty("minimumFareMinor").GetInt64());
    }

    [Fact]
    public async Task Anonymous_AndWrongRole_AreRejected()
    {
        using var anon = Client(null, role: null);
        using var unauth = await anon.GetAsync("/pricing/tiers");
        Assert.Equal(HttpStatusCode.Unauthorized, unauth.StatusCode);
        Assert.Equal("UNAUTHENTICATED", Str(await BodyAsync(unauth), "code"));

        using var driver = Client("driver-pricing", "Driver");
        using var forbidden = await driver.GetAsync("/pricing/tiers");
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);
        Assert.Equal("FORBIDDEN", Str(await BodyAsync(forbidden), "code"));
    }

    [Fact]
    public async Task UnavailableTable_Returns503StandardEnvelope()
    {
        // Replace the deployment options AFTER Program startup validation so
        // ResolveTable fails per request instead of failing host startup.
        using var host = _factory.WithWebHostBuilder(builder =>
            builder.ConfigureTestServices(services =>
            {
                var descriptor = services.SingleOrDefault(
                    d => d.ServiceType == typeof(PricingOptions));
                if (descriptor is not null) services.Remove(descriptor);
                services.AddSingleton(new PricingOptions { TableVersion = "p9-v9" });
            }));
        using var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", "rider-pricing-unavailable");
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");

        using var response = await client.GetAsync("/pricing/tiers");

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("INFRASTRUCTURE_ERROR", Str(body, "code"));
        Assert.Equal("RETRY_SAME_COMMAND", Str(body, "retryDirective"));
        Assert.False(body.TryGetProperty("tiers", out _));
    }
}
