using System.Net;
using System.Text.Json;

namespace Gateway.Tests;

public sealed class MobileAuthorityTests
{
    private const string QuoteBody =
        """{"pickup":{"latitude":21.0287,"longitude":105.8524},"dropoff":{"latitude":21.0313,"longitude":105.8128},"serviceTier":"standard"}""";

    private static readonly Guid TripId = Guid.Parse("11111111-2222-3333-4444-555555555555");

    private const string SnapshotEvent =
        "event: snapshot\ndata: {\"tripId\":\"11111111-2222-3333-4444-555555555555\",\"state\":\"ASSIGNED\",\"version\":3}\n\n";

    private const string HeartbeatEvent = "event: heartbeat\ndata: {}\n\n";

    [Fact]
    public async Task Quotes_ForwardToTripWithRiderBodyAndHeaders()
    {
        var mobile = new FakeTripHandler
        {
            ResponseBody = """{"quoteId":"6f1c8e4e-0000-0000-0000-000000000001","fare":{"amountMinor":42000}}"""
        };
        var stream = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.JsonPost(
            "/quotes", QuoteBody, "rider-1", "Rider", "Bearer rider-token"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Contains("quoteId", await response.Content.ReadAsStringAsync());
        var request = Assert.Single(mobile.Requests);
        Assert.Equal("POST", request.Method);
        Assert.Equal("/quotes", request.Path);
        Assert.Equal(QuoteBody, request.Body);
        Assert.Equal("Bearer rider-token", request.Header("Authorization"));
        Assert.Equal("quote-test-key", request.Header("Idempotency-Key"));
        Assert.Equal("application/json", request.Header("Content-Type")!.Split(';')[0]);
        Assert.Empty(stream.Requests);
    }

    [Theory]
    [InlineData(null, null, HttpStatusCode.Unauthorized)]
    [InlineData("driver-1", "Driver", HttpStatusCode.Forbidden)]
    [InlineData("admin-1", "Admin", HttpStatusCode.Forbidden)]
    [InlineData("rider-1", null, HttpStatusCode.Forbidden)]
    public async Task Quotes_RequireRiderWithSubject(string? sub, string? role, HttpStatusCode expected)
    {
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.JsonPost("/quotes", QuoteBody, sub, role));

        Assert.Equal(expected, response.StatusCode);
        Assert.Empty(mobile.Requests);
    }

    [Theory]
    [InlineData(HttpStatusCode.BadRequest, """{"code":"VALIDATION_FAILED"}""")]
    [InlineData(HttpStatusCode.TooManyRequests, """{"code":"RATE_LIMITED"}""")]
    [InlineData(HttpStatusCode.InternalServerError, """{"code":"UPSTREAM_DETAIL","detail":"must not leak"}""")]
    public async Task Quotes_Upstream4xxAnd5xxPassThrough(HttpStatusCode status, string body)
    {
        var mobile = new FakeTripHandler { Status = status, ResponseBody = body };
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.JsonPost(
            "/quotes", QuoteBody, "rider-1", "Rider"));

        Assert.Equal(status, response.StatusCode);
        Assert.Equal(body, await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Quotes_TransportFailureBecomesStableEnvelope()
    {
        var mobile = new FakeTripHandler { Failure = new HttpRequestException("connection refused") };
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.JsonPost(
            "/quotes", QuoteBody, "rider-1", "Rider"));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("UNKNOWN_OUTCOME", json.RootElement.GetProperty("code").GetString());
        Assert.Equal("RECONCILE_EXISTING", json.RootElement.GetProperty("retryDirective").GetString());
        Assert.DoesNotContain("connection refused", json.RootElement.GetRawText());
    }

    [Theory]
    [InlineData("/driver/earnings/summary")]
    [InlineData("/driver/earnings/daily?days=7")]
    [InlineData("/driver/earnings/trips?limit=20")]
    public async Task Earnings_ForwardToTripForDriver(string path)
    {
        var mobile = new FakeTripHandler { ResponseBody = """{"driverId":"driver-1","currency":"VND"}""" };
        var stream = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(
            path, "driver-1", "Driver", "Bearer driver-token"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var forwarded = Assert.Single(mobile.Requests);
        Assert.Equal("trip.test", forwarded.Host);
        Assert.Equal(path.Split('?')[0], forwarded.Path);
        Assert.Equal("Bearer driver-token", forwarded.Header("Authorization"));
        Assert.Empty(stream.Requests);
    }

    [Fact]
    public async Task DriverRatingSummary_ForwardsToTripForDriver()
    {
        var mobile = new FakeTripHandler { ResponseBody = """{"average":4.5,"count":2}""" };
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(
            "/driver/rating-summary", "driver-1", "Driver", "Bearer driver-token"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("""{"average":4.5,"count":2}""", await response.Content.ReadAsStringAsync());
        var forwarded = Assert.Single(mobile.Requests);
        Assert.Equal("trip.test", forwarded.Host);
        Assert.Equal("/driver/rating-summary", forwarded.Path);
        Assert.Equal("Bearer driver-token", forwarded.Header("Authorization"));
    }

    [Theory]
    [InlineData("/driver/earnings/summary", null, null, HttpStatusCode.Unauthorized)]
    [InlineData("/driver/earnings/summary", "rider-1", "Rider", HttpStatusCode.Forbidden)]
    [InlineData("/driver/earnings/summary", "driver-1", null, HttpStatusCode.Forbidden)]
    [InlineData("/driver/earnings/daily", null, null, HttpStatusCode.Unauthorized)]
    [InlineData("/driver/earnings/daily", "rider-1", "Rider", HttpStatusCode.Forbidden)]
    [InlineData("/driver/earnings/trips?limit=20", "rider-1", "Rider", HttpStatusCode.Forbidden)]
    [InlineData("/driver/rating-summary", "driver-1", null, HttpStatusCode.Forbidden)]
    [InlineData("/driver/rating-summary", "rider-1", "Rider", HttpStatusCode.Forbidden)]
    public async Task Earnings_RequireDriverWithSubject(
        string path, string? sub, string? role, HttpStatusCode expected)
    {
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(path, sub, role));

        Assert.Equal(expected, response.StatusCode);
        Assert.Empty(mobile.Requests);
    }

    [Fact]
    public async Task GenericDriverRoute_StillForwardsOtherPathsToDriver()
    {
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(
            "/driver/online", "driver-1", "Driver"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var forwarded = Assert.Single(mobile.Requests);
        Assert.Equal("driver.test", forwarded.Host);
        Assert.Equal("/driver/online", forwarded.Path);
    }

    [Theory]
    [InlineData("/driver/state")]
    [InlineData("/driver/rides/active")]
    [InlineData("/driver-offers/current")]
    [InlineData("/driver/earnings/summary")]
    [InlineData("/driver/earnings/trips")]
    [InlineData("/driver/rating-summary")]
    public async Task UnapprovedDriver_IsForbiddenBeforeForwarding(string path)
    {
        var mobile = new FakeTripHandler();
        var stream = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(
            path, "driver-1", "Driver", driverApproved: false));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("DRIVER_NOT_APPROVED", json.RootElement.GetProperty("code").GetString());
        Assert.Empty(mobile.Requests);
        Assert.Empty(stream.Requests);
    }

    [Fact]
    public async Task UnapprovedDriverEvents_IsForbiddenBeforeUpstream()
    {
        var stream = new FakeTripHandler();
        using var factory = MobileTestHost.Create(new FakeTripHandler(), stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(MobileTestHost.Get(
            $"/driver/rides/{TripId}/events", "driver-1", "Driver", driverApproved: false));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("DRIVER_NOT_APPROVED", json.RootElement.GetProperty("code").GetString());
        Assert.Empty(stream.Requests);
    }

    [Fact]
    public async Task ApprovedDriver_ReachesDriverAndTripDriverRoutes()
    {
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var driverState = await client.SendAsync(MobileTestHost.Get(
            "/driver/state", "driver-1", "Driver", driverApproved: true));
        using var earnings = await client.SendAsync(MobileTestHost.Get(
            "/driver/earnings/summary", "driver-1", "Driver", driverApproved: true));

        Assert.Equal(HttpStatusCode.OK, driverState.StatusCode);
        Assert.Equal(HttpStatusCode.OK, earnings.StatusCode);
        Assert.Equal(2, mobile.Requests.Count);
    }

    [Fact]
    public async Task RiderEvents_StreamsChunksWithoutBufferingAndPreservesHeaders()
    {
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var stream = new FakeTripHandler
        {
            Responder = _ => MobileTestHost.EventStream(SnapshotEvent, HeartbeatEvent, release)
        };
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, stream);
        using var client = factory.CreateClient();
        var request = MobileTestHost.Get(
            $"/rides/{TripId}/events?since=7", "rider-1", "Rider",
            "Bearer rider-token", lastEventId: "41");

        using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("text/event-stream", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal("no-cache", response.Headers.CacheControl?.ToString());
        Assert.Equal("no", response.Headers.GetValues("X-Accel-Buffering").Single());
        Assert.Null(response.Content.Headers.ContentLength);

        var body = await response.Content.ReadAsStreamAsync();
        var first = await MobileTestHost.ReadAtLeastAsync(body, SnapshotEvent.Length, TimeSpan.FromSeconds(5));
        Assert.Equal(SnapshotEvent, first);
        Assert.False(release.Task.IsCompleted, "Gateway buffered the first event until upstream completed.");

        release.SetResult();
        Assert.Equal(HeartbeatEvent, await MobileTestHost.ReadToEndAsync(body, TimeSpan.FromSeconds(5)));

        var forwarded = Assert.Single(stream.Requests);
        Assert.Equal($"/rides/{TripId}/events?since=7", forwarded.PathAndQuery);
        Assert.Equal("Bearer rider-token", forwarded.Header("Authorization"));
        Assert.Equal("41", forwarded.Header("Last-Event-ID"));
        Assert.Equal("text/event-stream", forwarded.Header("Accept"));
        Assert.Empty(mobile.Requests);
    }

    [Fact]
    public async Task DriverEvents_ForwardThroughDedicatedTripRoute()
    {
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        release.SetResult();
        var stream = new FakeTripHandler
        {
            Responder = _ => MobileTestHost.EventStream(SnapshotEvent, HeartbeatEvent, release)
        };
        var mobile = new FakeTripHandler();
        using var factory = MobileTestHost.Create(mobile, stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            MobileTestHost.Get($"/driver/rides/{TripId}/events", "driver-1", "Driver"),
            HttpCompletionOption.ResponseHeadersRead);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadAsStringAsync();
        Assert.Equal(SnapshotEvent + HeartbeatEvent, body);
        Assert.Equal("/driver/rides/" + TripId + "/events", Assert.Single(stream.Requests).Path);
        Assert.Empty(mobile.Requests);
    }

    [Theory]
    [InlineData("/rides/{0}/events", null, null, HttpStatusCode.Unauthorized)]
    [InlineData("/rides/{0}/events", "rider-1", "Admin", HttpStatusCode.Forbidden)]
    [InlineData("/rides/{0}/events", "rider-1", null, HttpStatusCode.Forbidden)]
    [InlineData("/driver/rides/{0}/events", null, "Driver", HttpStatusCode.Unauthorized)]
    [InlineData("/driver/rides/{0}/events", "driver-1", "Admin", HttpStatusCode.Forbidden)]
    public async Task Events_RequireRiderOrDriverWithSubject(
        string path, string? sub, string? role, HttpStatusCode expected)
    {
        var stream = new FakeTripHandler();
        using var factory = MobileTestHost.Create(new FakeTripHandler(), stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            MobileTestHost.Get(string.Format(path, TripId), sub, role));

        Assert.Equal(expected, response.StatusCode);
        Assert.Empty(stream.Requests);
    }

    [Fact]
    public async Task Events_TransportFailureBeforeHeadersBecomesStableEnvelope()
    {
        var stream = new FakeTripHandler { Failure = new HttpRequestException("upstream refused") };
        using var factory = MobileTestHost.Create(new FakeTripHandler(), stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            MobileTestHost.Get($"/rides/{TripId}/events", "rider-1", "Rider"));

        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("UNKNOWN_OUTCOME", json.RootElement.GetProperty("code").GetString());
        Assert.DoesNotContain("upstream refused", json.RootElement.GetRawText());
    }

    [Theory]
    [InlineData(HttpStatusCode.Unauthorized, """{"code":"UNAUTHENTICATED"}""")]
    [InlineData(HttpStatusCode.Forbidden, """{"code":"FORBIDDEN"}""")]
    [InlineData(HttpStatusCode.NotFound, """{"code":"NOT_FOUND"}""")]
    [InlineData(HttpStatusCode.ServiceUnavailable, """{"code":"DEPENDENCY_UNAVAILABLE"}""")]
    public async Task Events_UpstreamRejectionPassesStatusAndBody(HttpStatusCode status, string body)
    {
        var stream = new FakeTripHandler { Status = status, ResponseBody = body };
        using var factory = MobileTestHost.Create(new FakeTripHandler(), stream);
        using var client = factory.CreateClient();

        using var response = await client.SendAsync(
            MobileTestHost.Get($"/rides/{TripId}/events", "rider-1", "Rider"));

        Assert.Equal(status, response.StatusCode);
        Assert.Equal("application/json", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal(body, await response.Content.ReadAsStringAsync());
    }

    private const string ProfilePatchBody = """{"displayName":"Nguyễn An","phone":"+84912345678"}""";

    [Fact]
    public async Task ProfilePatch_ForwardsToIdentityWithMethodBodyAndBearer()
    {
        var mobile = new FakeTripHandler
        {
            ResponseBody =
                """{"accountId":"rider-1","role":"Rider","approved":true,"displayName":"Nguyễn An","phone":"+84912345678"}"""
        };
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var request = MobileTestHost.JsonPost(
            "/auth/me", ProfilePatchBody, "rider-1", "Rider", "Bearer rider-token");
        request.Method = HttpMethod.Patch;
        using var response = await client.SendAsync(request);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var forwarded = Assert.Single(mobile.Requests);
        Assert.Equal("PATCH", forwarded.Method);
        Assert.Equal("/auth/me", forwarded.Path);
        Assert.Equal(ProfilePatchBody, forwarded.Body);
        Assert.Equal("Bearer rider-token", forwarded.Header("Authorization"));
    }

    [Fact]
    public async Task ProfilePatch_WithoutBearer_IsForwardedAndEndsInTheIdentityAnswer()
    {
        // The gateway must not pre-authorize /auth (login/register are public),
        // so a missing bearer reaches Identity, which fails closed with 401.
        var mobile = new FakeTripHandler
        {
            Status = HttpStatusCode.Unauthorized,
            ResponseBody = """{"code":"UNAUTHENTICATED","message":"The session is missing."}"""
        };
        using var factory = MobileTestHost.Create(mobile, new FakeTripHandler());
        using var client = factory.CreateClient();

        using var request = new HttpRequestMessage(HttpMethod.Patch, "/auth/me")
        {
            Content = new StringContent(ProfilePatchBody, System.Text.Encoding.UTF8, "application/json")
        };
        using var response = await client.SendAsync(request);

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        var forwarded = Assert.Single(mobile.Requests);
        Assert.Equal("PATCH", forwarded.Method);
        Assert.Null(forwarded.Header("Authorization"));
    }
}
