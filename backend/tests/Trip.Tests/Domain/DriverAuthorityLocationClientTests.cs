using System.Net;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Configuration;
using Trip.Application;

namespace Trip.Tests.Domain;

// No-Docker proofs for the Trip -> Driver location authority adapter and the
// wire shape the Rider map consumes. Absence is always null; malformed or
// mismatched authority bodies throw rather than yielding a coordinate.
public sealed class DriverAuthorityLocationClientTests
{
    private static readonly DateTime CapturedAt =
        new(2026, 11, 27, 8, 0, 0, DateTimeKind.Utc);

    private static IConfiguration Config(bool configured = true) =>
        new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["DriverAuthority:BaseUrl"] = configured ? "https://driver.test/" : null,
            ["DriverAuthority:BearerToken"] = configured ? "test-bearer" : null,
        }).Build();

    private static DriverAuthorityClient Client(
        HttpStatusCode status, string body, string? driverId = null)
    {
        var handler = new StubHandler(_ => new HttpResponseMessage(status)
        {
            Content = new StringContent(body, Encoding.UTF8, "application/json"),
        });
        return new DriverAuthorityClient(
            new SingleClientFactory(handler), Config());
    }

    private static string Body(
        string driverId = "driver-1",
        double latitude = 10.77,
        double longitude = 106.70,
        string? capturedAt = null,
        double? accuracyMeters = 4.5,
        string status = "ON_TRIP") => JsonSerializer.Serialize(new
        {
            driverId,
            latitude,
            longitude,
            capturedAt = capturedAt ?? "2026-11-27T08:00:00Z",
            accuracyMeters,
            status,
        });

    [Fact]
    public async Task NotFound_ReturnsNull()
    {
        var client = Client(HttpStatusCode.NotFound, "{}");
        Assert.Null(await client.GetLocationAsync("driver-1", CancellationToken.None));
    }

    [Fact]
    public async Task Unconfigured_ReturnsNullWithoutDefaultCoordinates()
    {
        var handler = new StubHandler(_ => throw new InvalidOperationException("must not call"));
        var client = new DriverAuthorityClient(new SingleClientFactory(handler), Config(false));
        Assert.Null(await client.GetLocationAsync("driver-1", CancellationToken.None));
    }

    [Fact]
    public async Task ValidBody_ReturnsTypedLocation()
    {
        var client = Client(HttpStatusCode.OK, Body());
        var result = await client.GetLocationAsync("driver-1", CancellationToken.None);
        Assert.NotNull(result);
        Assert.Equal("driver-1", result.DriverId);
        Assert.Equal(10.77, result.Latitude);
        Assert.Equal(106.70, result.Longitude);
        Assert.Equal(CapturedAt, result.CapturedAt.ToUniversalTime());
        Assert.Equal(4.5, result.AccuracyMeters);
        Assert.Equal("ON_TRIP", result.Status);
    }

    [Theory]
    [InlineData("someone-else", "ON_TRIP")]
    [InlineData("driver-1", "")]
    public async Task InvalidIdentityOrStatus_Throws(string driverId, string status)
    {
        var client = Client(HttpStatusCode.OK, Body(driverId, status: status));
        await Assert.ThrowsAsync<JsonException>(() =>
            client.GetLocationAsync("driver-1", CancellationToken.None));
    }

    [Fact]
    public async Task MissingCapturedAt_Throws()
    {
        var client = Client(HttpStatusCode.OK, Body(capturedAt: "0001-01-01T00:00:00Z"));
        await Assert.ThrowsAsync<JsonException>(() =>
            client.GetLocationAsync("driver-1", CancellationToken.None));
    }

    [Fact]
    public async Task ServerFailure_Throws()
    {
        var client = Client(HttpStatusCode.InternalServerError, "{}");
        await Assert.ThrowsAsync<HttpRequestException>(() =>
            client.GetLocationAsync("driver-1", CancellationToken.None));
    }

    [Fact]
    public void Snapshot_SerializesWithTheRiderMapFieldNames()
    {
        var json = JsonSerializer.Serialize(
            new DriverLocationSnapshot("driver-1", 10.77, 106.70, CapturedAt, 4.5, "ON_TRIP"),
            new JsonSerializerOptions(JsonSerializerDefaults.Web));
        using var document = JsonDocument.Parse(json);
        Assert.Equal(
            new[] { "driverId", "latitude", "longitude", "capturedAt", "accuracyMeters", "status" },
            document.RootElement.EnumerateObject().Select(x => x.Name));
    }

    private sealed class SingleClientFactory(HttpMessageHandler handler) : IHttpClientFactory
    {
        private readonly HttpClient _client = new(handler)
        {
            BaseAddress = new Uri("https://driver.test/"),
        };

        public HttpClient CreateClient(string name) => _client;
    }

    private sealed class StubHandler(
        Func<HttpRequestMessage, HttpResponseMessage> responder) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(responder(request));
    }
}
