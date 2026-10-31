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

    [Fact]
    public void Opens_after_threshold_and_allows_exactly_one_half_open_probe()
    {
        var clock = new ManualTimeProvider(new DateTimeOffset(2026, 10, 30, 12, 0, 0, TimeSpan.Zero));
        var breaker = new DriverAuthorityCircuitBreaker(clock, failureThreshold: 2,
            openDuration: TimeSpan.FromSeconds(10));

        Assert.True(breaker.TryEnter(out var firstReason));
        Assert.Equal("closed", firstReason);
        breaker.RecordFailure();
        Assert.True(breaker.TryEnter(out var secondReason));
        Assert.Equal("closed", secondReason);
        breaker.RecordFailure();

        Assert.True(breaker.IsOpen);
        Assert.False(breaker.TryEnter(out var openReason));
        Assert.Equal("circuit-open", openReason);

        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.True(breaker.TryEnter(out var probeReason));
        Assert.Equal("half-open-probe", probeReason);
        Assert.False(breaker.TryEnter(out var busyReason));
        Assert.Equal("circuit-half-open-busy", busyReason);

        breaker.RecordSuccess();
        Assert.False(breaker.IsOpen);
        Assert.True(breaker.TryEnter(out _));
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
