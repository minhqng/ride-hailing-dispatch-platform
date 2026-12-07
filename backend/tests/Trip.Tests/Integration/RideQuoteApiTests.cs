using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP proofs for POST /quotes on the REAL Trip Program entrypoint. These
// tests use the test-auth WAF host only: no PostgreSQL, no containers. The
// quote path must work without a Trip database because it is read-only and
// never creates a Trip row.
public sealed class RideQuoteApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripApiFactory _factory;

    public RideQuoteApiTests(TripApiFactory factory)
    {
        _factory = factory;
    }

    private static string Rider() => "rider-quote-" + Guid.NewGuid().ToString("N");

    private HttpClient RiderClient(string? role = "Rider")
    {
        var client = _factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", Rider());
        if (role is not null)
        {
            client.DefaultRequestHeaders.Add("X-Test-Role", role);
        }

        return client;
    }

    private static HttpRequestMessage Quote(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon) =>
        new(HttpMethod.Post, "/quotes")
        {
            Content = JsonContent.Create(new
            {
                pickup = new { latitude = pickupLat, longitude = pickupLon },
                dropoff = new { latitude = dropoffLat, longitude = dropoffLon },
            }),
        };

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response)
    {
        var text = await response.Content.ReadAsStringAsync();
        return JsonDocument.Parse(text).RootElement;
    }

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task ValidQuote_ReturnsOkContract_WithSharedFareVersion()
    {
        using var client = RiderClient();
        using var response = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);

        Assert.True(Guid.TryParse(Str(body, "quoteId"), out _));
        Assert.Equal("quote-v2", Str(body, "quoteVersion"));

        Assert.True(body.TryGetProperty("fare", out var fare));
        Assert.Equal(80861, fare.GetProperty("amountMinor").GetInt64());
        Assert.Equal("VND", fare.GetProperty("currency").GetString());
        Assert.Equal("p1-v1", fare.GetProperty("priceVersion").GetString());

        Assert.True(body.TryGetProperty("pricing", out var pricing));
        Assert.Equal(12_000, pricing.GetProperty("baseMinor").GetInt64());
        Assert.Equal(2_000, pricing.GetProperty("bookingMinor").GetInt64());
        Assert.Equal(80_861, pricing.GetProperty("totalMinor").GetInt64());
        Assert.Equal("STRAIGHT_LINE", pricing.GetProperty("distanceSource").GetString());
        Assert.Equal(
            pricing.GetProperty("baseMinor").GetInt64() +
            pricing.GetProperty("distanceMinor").GetInt64() +
            pricing.GetProperty("timeMinor").GetInt64() +
            pricing.GetProperty("bookingMinor").GetInt64() +
            pricing.GetProperty("minFareAdjustmentMinor").GetInt64() +
            pricing.GetProperty("surgeMinor").GetInt64() -
            pricing.GetProperty("promoDiscountMinor").GetInt64(),
            pricing.GetProperty("totalMinor").GetInt64());

        Assert.True(body.GetProperty("distanceKm").GetDouble() > 7.0);
        Assert.True(body.GetProperty("etaMinutes").GetInt32() >= 1);

        var frozenAt = fare.GetProperty("frozenAt").GetDateTime();
        var expiresAt = body.GetProperty("expiresAt").GetDateTime();
        Assert.Equal(TimeSpan.FromMinutes(5), expiresAt - frozenAt);
    }

    [Fact]
    public async Task Quote_IsDeterministic_ForSamePoints()
    {
        using var client = RiderClient();
        using var first = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));
        using var second = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));

        var a = await BodyAsync(first);
        var b = await BodyAsync(second);

        Assert.Equal(
            a.GetProperty("fare").GetProperty("amountMinor").GetInt64(),
            b.GetProperty("fare").GetProperty("amountMinor").GetInt64());
        Assert.Equal(
            a.GetProperty("fare").GetProperty("priceVersion").GetString(),
            b.GetProperty("fare").GetProperty("priceVersion").GetString());
        Assert.Equal(
            a.GetProperty("distanceKm").GetDouble(),
            b.GetProperty("distanceKm").GetDouble());
        Assert.Equal(
            a.GetProperty("etaMinutes").GetInt32(),
            b.GetProperty("etaMinutes").GetInt32());
    }

    [Fact]
    public async Task QuoteWithOneStop_PricesFullRoute_AndReturnsOrderedStops()
    {
        var stop = new GeoPoint(10.800, 106.680);
        var direct = GeoMath.HaversineMeters(10.772, 106.698, 10.818, 106.652);
        var full = GeoMath.HaversineMeters(
                10.772, 106.698, stop.Latitude, stop.Longitude) +
            GeoMath.HaversineMeters(stop.Latitude, stop.Longitude, 10.818, 106.652);

        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            stops = new[] { new { latitude = stop.Latitude, longitude = stop.Longitude } },
        });

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);

        Assert.True(body.TryGetProperty("stops", out var stops));
        Assert.Equal(JsonValueKind.Array, stops.ValueKind);
        Assert.Equal(1, stops.GetArrayLength());
        Assert.Equal(stop.Latitude, stops[0].GetProperty("latitude").GetDouble());
        Assert.Equal(stop.Longitude, stops[0].GetProperty("longitude").GetDouble());

        var distanceKm = body.GetProperty("distanceKm").GetDouble();
        Assert.Equal(full / 1000.0, distanceKm, 3);
        Assert.True(full > direct);
    }

    [Fact]
    public async Task ThreeStops_Returns400ValidationError()
    {
        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            stops = new[]
            {
                new { latitude = 10.780, longitude = 106.690 },
                new { latitude = 10.795, longitude = 106.675 },
                new { latitude = 10.805, longitude = 106.660 },
            },
        });

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
    }

    [Fact]
    public async Task StopEqualToPickup_Returns400ValidationError()
    {
        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            stops = new[] { new { latitude = 10.772, longitude = 106.698 } },
        });

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Theory]
    [InlineData(91.0, 0.0, 10.0, 0.0)]
    [InlineData(10.0, 181.0, 10.0, 0.0)]
    [InlineData(10.0, 0.0, -91.0, 0.0)]
    public async Task InvalidCoordinates_Returns400Envelope(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon)
    {
        using var client = RiderClient();
        using var response = await client.SendAsync(
            Quote(pickupLat, pickupLon, dropoffLat, dropoffLon));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task MissingDropoff_Returns400Envelope()
    {
        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
        });

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task MissingCoordinateField_Returns400Envelope()
    {
        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
        });

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Theory]
    [InlineData("{\"pickup\":{\"latitude\":NaN,\"longitude\":106.698},\"dropoff\":{\"latitude\":10.818,\"longitude\":106.652}}")]
    [InlineData("{\"pickup\":{\"latitude\":1e400,\"longitude\":106.698},\"dropoff\":{\"latitude\":10.818,\"longitude\":106.652}}")]
    [InlineData("{\"pickup\":{\"latitude\":10.772,\"longitude\":106.698},")]
    public async Task MalformedOrNonFiniteJson_Returns400Envelope(string json)
    {
        using var client = RiderClient();
        using var response = await client.PostAsync("/quotes",
            new StringContent(json, Encoding.UTF8, "application/json"));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task Unauthenticated_Returns401Envelope()
    {
        using var client = _factory.CreateClient();
        using var response = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("UNAUTHENTICATED", Str(body, "code"));
        Assert.Equal("REAUTH_OR_USER_ACTION", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task WrongRole_Returns403Envelope()
    {
        using var client = RiderClient(role: "Driver");
        using var response = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("FORBIDDEN", Str(body, "code"));
        Assert.Equal("REAUTH_OR_USER_ACTION", Str(body, "retryDirective"));
    }

    private HttpClient ClientWithSettings(params (string Key, string Value)[] settings)
    {
        var host = _factory.WithWebHostBuilder(builder =>
        {
            foreach (var (key, value) in settings) builder.UseSetting(key, value);
        });
        var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", Rider());
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        return client;
    }

    [Fact]
    public async Task PromoCode_IsServerValidated_AndBreakdownCarriesDiscount()
    {
        using var client = ClientWithSettings(
            ("Pricing:Promos:0:Code", "toi10"),
            ("Pricing:Promos:0:Percent", "10"),
            ("Pricing:Promos:0:MaxDiscountMinor", "20000"),
            ("Pricing:Promos:0:MinSubtotalMinor", "0"),
            ("Pricing:Promos:0:ValidFromUtc", "2020-01-01T00:00:00Z"),
            ("Pricing:Promos:0:ValidToUtc", "2100-01-01T00:00:00Z"));

        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            serviceTier = "CAR",
            paymentMethod = "CARD",
            promoCode = "ToI10",
        });

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("TOI10", Str(body, "promoCode"));
        var pricing = body.GetProperty("pricing");
        Assert.Equal(13_115, pricing.GetProperty("promoDiscountMinor").GetInt64());
        Assert.Equal(118_038, pricing.GetProperty("totalMinor").GetInt64());
    }

    [Fact]
    public async Task InvalidPromo_Returns400PromoInvalid()
    {
        using var client = RiderClient();
        using var response = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            promoCode = "NOPE",
        });

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("PROMO_INVALID", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task RouteUnavailable_FailsClosed_With503()
    {
        using var client = ClientWithSettings(
            ("Pricing:ValhallaBaseUrl", "http://127.0.0.1:1"),
            ("Pricing:AllowStraightLineFallback", "false"),
            ("Pricing:StraightLineFallbackInDevelopment", "false"),
            ("Pricing:RouteTimeoutSeconds", "1"));

        using var response = await client.SendAsync(
            Quote(10.772, 106.698, 10.818, 106.652));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("ROUTE_UNAVAILABLE", Str(body, "code"));
        Assert.Equal("RETRY_SAME_COMMAND", Str(body, "retryDirective"));
    }
}
