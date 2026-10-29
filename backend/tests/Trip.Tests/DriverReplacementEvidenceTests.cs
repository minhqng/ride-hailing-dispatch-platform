using System.Net;
using System.Text;
using Microsoft.Extensions.Configuration;
using Trip.Application;

namespace Trip.Tests;

// The Trip -> Driver evidence hop must never turn a temporary transport or
// payload failure into a conclusive denial; Matching would dead-letter it.
public sealed class DriverReplacementEvidenceTests
{
    private static readonly TripReplacementAttempt Identity =
        new(Guid.NewGuid(), 0, 0, "driver-evidence-1", Guid.NewGuid(), 1);

    private sealed class Factory(HttpMessageHandler handler) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => new(handler, disposeHandler: false)
        {
            BaseAddress = new Uri("https://driver-evidence.test/")
        };
    }

    private sealed class Handler(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> respond)
        : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) =>
            respond(request, ct);
    }

    private static HttpDriverReplacementEvidence Evidence(
        Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> respond)
    {
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["DriverReplacementEvidence:BaseUrl"] = "https://driver-evidence.test/",
            ["DriverReplacementEvidence:BearerToken"] = "test-token",
        }).Build();
        return new(new Factory(new Handler(respond)), config);
    }

    private static HttpResponseMessage Json(string body) => new(HttpStatusCode.OK)
    {
        Content = new StringContent(body, Encoding.UTF8, "application/json")
    };

    [Fact]
    public async Task Exact_release_is_normalized_to_utc_instant()
    {
        // Explicit +07:00 is the same instant as 00:05Z.
        var evidence = await Evidence((_, _) => Task.FromResult(Json($$"""
            {
              "kind": "HistoricallyReleased",
              "driverId": "{{Identity.DriverId}}",
              "tripId": "{{Identity.TripId:D}}",
              "reservationId": "{{Identity.ReservationId:D}}",
              "releasedAt": "2026-10-25T07:05:00+07:00"
            }
            """))).QueryAsync(Identity, default);

        Assert.Equal("HistoricallyReleased", evidence.Kind);
        Assert.Equal(new DateTimeOffset(2026, 10, 25, 0, 5, 0, TimeSpan.Zero), evidence.ReleasedAt!.Value);
        Assert.Equal(new DateTime(2026, 10, 25, 0, 5, 0, DateTimeKind.Utc), evidence.ReleasedAt.Value.UtcDateTime);
    }

    [Fact]
    public async Task Non_success_status_is_unavailable()
    {
        var evidence = await Evidence((_, _) => Task.FromResult(
            new HttpResponseMessage(HttpStatusCode.ServiceUnavailable))).QueryAsync(Identity, default);
        Assert.Equal("Unavailable", evidence.Kind);
        Assert.Equal("driver-evidence-http-503", evidence.Reason);
    }

    [Fact]
    public async Task Malformed_success_body_is_unavailable()
    {
        var evidence = await Evidence((_, _) => Task.FromResult(Json("not-json")))
            .QueryAsync(Identity, default);
        Assert.Equal("Unavailable", evidence.Kind);
        Assert.Equal("driver-evidence-malformed", evidence.Reason);
    }

    [Fact]
    public async Task Transport_failure_is_unavailable()
    {
        var evidence = await Evidence((_, _) => throw new HttpRequestException("down"))
            .QueryAsync(Identity, default);
        Assert.Equal("Unavailable", evidence.Kind);
        Assert.Equal("driver-evidence-transport", evidence.Reason);
    }

    [Fact]
    public async Task Stalled_driver_is_a_bounded_timeout()
    {
        var evidence = await Evidence(async (_, ct) =>
        {
            await Task.Delay(Timeout.Infinite, ct);
            return Json("{}");
        }).QueryAsync(Identity, default);

        Assert.Equal("Unavailable", evidence.Kind);
        Assert.Equal("driver-evidence-timeout", evidence.Reason);
    }

    [Fact]
    public async Task Caller_cancellation_is_not_masked_as_unavailable()
    {
        var cancelled = new CancellationToken(canceled: true);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            Evidence((_, _) => Task.FromResult(Json("{}"))).QueryAsync(Identity, cancelled));
    }
}
