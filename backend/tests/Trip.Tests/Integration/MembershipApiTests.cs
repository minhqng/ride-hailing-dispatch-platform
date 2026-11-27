using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Xunit;

namespace Trip.Tests.Integration;

// No-database membership contract proofs: auth/ownership, demo override and
// server-owned benefits. Tier computation from real Trip stats is covered by
// the PostgreSQL product-parity tests when Docker is available.
public sealed class MembershipApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripApiFactory _factory;

    public MembershipApiTests(TripApiFactory factory)
    {
        _factory = factory;
    }

    private HttpClient Client(string subject, string? role = "Rider")
    {
        var client = _factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response) =>
        JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task DemoRider_IsGoldWithoutDatabase()
    {
        using var client = Client("rider-demo");
        using var response = await client.GetAsync("/membership/me");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("rider-demo", Str(body, "riderId"));
        Assert.Equal("GOLD", Str(body, "tier"));
        Assert.True(body.GetProperty("isOverride").GetBoolean());
        Assert.Equal(5, body.GetProperty("benefits").GetProperty("discountPercent").GetInt32());
        Assert.Equal(0, body.GetProperty("stats").GetProperty("completedTrips").GetInt32());
        Assert.Equal("PLATINUM", Str(body, "nextTier"));
    }

    [Fact]
    public async Task NormalRider_IsBronze()
    {
        using var client = Client("rider-membership-" + Guid.NewGuid().ToString("N"));
        using var response = await client.GetAsync("/membership/me");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("BRONZE", Str(body, "tier"));
        Assert.False(body.GetProperty("isOverride").GetBoolean());
        Assert.Equal("SILVER", Str(body, "nextTier"));
        Assert.True(body.TryGetProperty("progress", out var progress) &&
            progress.ValueKind == JsonValueKind.Object);
    }

    [Fact]
    public async Task Quote_AppliesDemoMembershipDiscount_AndExposesTier()
    {
        using var client = Client("rider-demo");
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            serviceTier = "CAR",
            paymentMethod = "CARD",
        });

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        var pricing = body.GetProperty("pricing");
        Assert.Equal("GOLD", pricing.GetProperty("membershipTier").GetString());
        Assert.Equal(6558, pricing.GetProperty("membershipDiscountMinor").GetInt64());
        Assert.Equal(124595, pricing.GetProperty("totalMinor").GetInt64());
        Assert.Equal(124595, body.GetProperty("fare").GetProperty("amountMinor").GetInt64());
    }

    [Fact]
    public async Task Unauthenticated_AndWrongRole_AreRejected()
    {
        using var anon = _factory.CreateClient();
        using var unauth = await anon.GetAsync("/membership/me");
        Assert.Equal(HttpStatusCode.Unauthorized, unauth.StatusCode);
        Assert.Equal("UNAUTHENTICATED", Str(await BodyAsync(unauth), "code"));

        using var driver = Client("driver-membership", "Driver");
        using var forbidden = await driver.GetAsync("/membership/me");
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);
        Assert.Equal("FORBIDDEN", Str(await BodyAsync(forbidden), "code"));
    }
}
