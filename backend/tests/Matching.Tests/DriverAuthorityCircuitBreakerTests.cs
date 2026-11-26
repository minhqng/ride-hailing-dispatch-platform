using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Matching.Application;
using Matching.Infrastructure;

namespace Matching.Tests;

/// <summary>
/// B-W12-04/B-W12-05: the breaker may only reduce offered work. It never
/// reports reservation success, never mints an identity and never converts a
/// business denial into an infrastructure fault.
/// </summary>
public sealed class DriverAuthorityCircuitBreakerTests
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    [Theory]
    [InlineData(false, "{broken")]
    [InlineData(false, "")]
    [InlineData(false, "{}")]
    [InlineData(false, "{\"outcome\":\"Reserved\"}")]
    [InlineData(true, "{broken")]
    [InlineData(true, "")]
    [InlineData(true, "[]")]
    [InlineData(true, "{\"kind\":\"CurrentlyOwned\"}")]
    [InlineData(true, "{\"kind\":\"ValidationFailure\"}")]
    [InlineData(true, "{\"kind\":\"ContradictoryIdentity\"}")]
    [InlineData(true, "{\"kind\":\"CurrentlyOwnedByOther\",\"driverId\":\"protocol\",\"status\":\"RESERVED\"}")]
    public async Task Invalid_protocol_accumulates_failures_and_reopens_failed_probe(bool query, string body)
    {
        var clock = new ManualTimeProvider(DateTimeOffset.UnixEpoch);
        var breaker = new DriverAuthorityCircuitBreaker(clock);
        var calls = 0;
        var identities = new List<string>();
        var authority = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(async request =>
        {
            calls++;
            identities.Add(query ? request.RequestUri!.ToString() : await request.Content!.ReadAsStringAsync());
            return new(HttpStatusCode.OK) { Content = new StringContent(body) };
        })), breaker: breaker);
        var identity = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "protocol", Guid.NewGuid(), 3);
        async Task Invoke()
        {
            if (query) Assert.IsType<ReservationQueryReply.DependencyUnavailable>(await authority.QueryAsync(identity, default));
            else Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await authority.ReserveAsync(identity, default));
        }
        for (var i = 0; i < 7; i++) await Invoke();
        Assert.True(breaker.IsOpen);
        Assert.Equal(5, calls);
        clock.Advance(TimeSpan.FromSeconds(10));
        await Invoke();
        Assert.True(breaker.IsOpen);
        await Invoke();
        Assert.Equal(6, calls);
        Assert.Single(identities.Distinct());
        Assert.Contains(identity.ReservationId.ToString("D"), identities[0]);
    }

    [Fact]
    public void Opens_after_threshold_and_allows_exactly_one_half_open_probe()
    {
        var clock = new ManualTimeProvider(new DateTimeOffset(2026, 10, 30, 12, 0, 0, TimeSpan.Zero));
        var breaker = new DriverAuthorityCircuitBreaker(clock, failureThreshold: 2,
            openDuration: TimeSpan.FromSeconds(10));

        Assert.True(breaker.TryEnter(out var first, out var firstReason));
        Assert.Equal("closed", firstReason);
        first!.Failure();
        Assert.True(breaker.TryEnter(out var second, out var secondReason));
        Assert.Equal("closed", secondReason);
        second!.Failure();

        Assert.True(breaker.IsOpen);
        Assert.False(breaker.TryEnter(out _, out var openReason));
        Assert.Equal("circuit-open", openReason);

        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.True(breaker.TryEnter(out var probe, out var probeReason));
        Assert.Equal("half-open-probe", probeReason);
        Assert.False(breaker.TryEnter(out _, out var busyReason));
        Assert.Equal("circuit-half-open-busy", busyReason);

        probe!.Success();
        Assert.False(breaker.IsOpen);
        Assert.True(breaker.TryEnter(out _, out _));
    }

    [Fact]
    public async Task Open_circuit_fails_fast_without_a_driver_call()
    {
        var clock = new ManualTimeProvider(new DateTimeOffset(2026, 10, 30, 12, 0, 0, TimeSpan.Zero));
        var breaker = new DriverAuthorityCircuitBreaker(clock, failureThreshold: 1,
            openDuration: TimeSpan.FromSeconds(30));
        var calls = 0;
        var authority = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
        {
            calls++;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.ServiceUnavailable));
        })), health: null, breaker: breaker);
        var identity = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "driver-circuit", Guid.NewGuid(), 3);

        var first = await authority.ReserveAsync(identity, CancellationToken.None);
        var second = await authority.ReserveAsync(identity, CancellationToken.None);

        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(first);
        var fastFail = Assert.IsType<ReservationReserveReply.DependencyUnavailable>(second);
        Assert.Contains("circuit-open", fastFail.Reason);
        Assert.Equal(1, calls);
    }

    [Fact]
    public async Task Business_denial_does_not_open_the_circuit()
    {
        var clock = new ManualTimeProvider(new DateTimeOffset(2026, 10, 30, 12, 0, 0, TimeSpan.Zero));
        var breaker = new DriverAuthorityCircuitBreaker(clock, failureThreshold: 1,
            openDuration: TimeSpan.FromSeconds(30));
        var calls = 0;
        var authority = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
        {
            calls++;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = JsonContent.Create(new { outcome = "NotAvailable", reason = "state" }, options: Json)
            });
        })), health: null, breaker: breaker);
        var identity = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "driver-business", Guid.NewGuid(), 3);

        var first = await authority.ReserveAsync(identity, CancellationToken.None);
        var second = await authority.ReserveAsync(identity, CancellationToken.None);

        Assert.IsType<ReservationReserveReply.NotAvailable>(first);
        Assert.IsType<ReservationReserveReply.NotAvailable>(second);
        Assert.Equal(2, calls);
        Assert.False(breaker.IsOpen);
    }

    [Fact]
    public async Task Valid_business_denial_resets_accumulated_failures()
    {
        var breaker = new DriverAuthorityCircuitBreaker(failureThreshold: 2);
        var replies = new Queue<HttpResponseMessage>([
            new(HttpStatusCode.ServiceUnavailable),
            new(HttpStatusCode.OK) { Content = JsonContent.Create(new { outcome = "VersionConflict", version = 5 }) },
            new(HttpStatusCode.ServiceUnavailable), new(HttpStatusCode.ServiceUnavailable)]);
        var authority = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(replies.Dequeue()))), breaker: breaker);
        var id = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "denial-reset", Guid.NewGuid(), 0);
        await authority.ReserveAsync(id, default);
        Assert.IsType<ReservationReserveReply.VersionConflict>(await authority.ReserveAsync(id, default));
        await authority.ReserveAsync(id, default);
        Assert.False(breaker.IsOpen);
        await authority.ReserveAsync(id, default);
        Assert.True(breaker.IsOpen);
    }

    private sealed class StubHandler(Func<HttpRequestMessage, Task<HttpResponseMessage>> respond) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            respond(request);
    }

    private sealed class StubFactory(HttpMessageHandler handler) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) =>
            new(handler, disposeHandler: false) { BaseAddress = new Uri("https://driver.test") };
    }
}
