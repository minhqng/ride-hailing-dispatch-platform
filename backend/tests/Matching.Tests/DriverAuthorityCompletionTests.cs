using System.Net;
using System.Net.Http.Json;
using Matching.Application;
using Matching.Infrastructure;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Matching.Tests;

public sealed class DriverAuthorityCompletionTests
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Dependency_budget_cancellation_counts_failure_while_caller_is_active(bool query)
    {
        var breaker = new DriverAuthorityCircuitBreaker(failureThreshold: 1);
        IDriverReservationAuthority authority = new HttpDriverReservationAuthority(new Factory(new CanceledHandler()), breaker: breaker);
        using var dependencyBudget = new CancellationTokenSource();
        dependencyBudget.Cancel();
        var id = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "owned-budget", Guid.NewGuid(), 0);
        if (query)
            Assert.IsType<ReservationQueryReply.DependencyUnavailable>(await authority.QueryAsync(id, dependencyBudget.Token, CancellationToken.None));
        else
            Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await authority.ReserveAsync(id, dependencyBudget.Token, CancellationToken.None));
        Assert.True(breaker.IsOpen);
    }
    [Fact]
    public async Task Caller_shutdown_cancellation_releases_current_probe_without_recording_failure()
    {
        var clock = new ManualTimeProvider(DateTimeOffset.UnixEpoch);
        var breaker = new DriverAuthorityCircuitBreaker(clock, 1);
        Assert.True(breaker.TryEnter(out var failure, out _));
        failure!.Failure();
        clock.Advance(TimeSpan.FromSeconds(10));
        var authority = new HttpDriverReservationAuthority(new Factory(new CanceledHandler()), breaker: breaker);
        using var shutdown = new CancellationTokenSource();
        shutdown.Cancel();
        var id = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "shutdown", Guid.NewGuid(), 0);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            authority.ReserveAsync(id, shutdown.Token, shutdown.Token));
        Assert.False(breaker.IsOpen);
        Assert.True(breaker.TryEnter(out var nextProbe, out var reason));
        Assert.Equal("half-open-probe", reason);
        failure.Dispose();
        Assert.False(breaker.TryEnter(out _, out _));
        nextProbe!.Dispose();
    }
    [Fact]
    public async Task Registered_authority_and_singleton_classify_timeout_cancellation_and_half_open_failure()
    {
        var clock = new ManualTimeProvider(DateTimeOffset.UnixEpoch);
        var breaker = new DriverAuthorityCircuitBreaker(clock, 1);
        var next = new Queue<Func<HttpResponseMessage>>();
        next.Enqueue(() => throw new TaskCanceledException("dependency-owned-timeout"));
        next.Enqueue(() => new(HttpStatusCode.ServiceUnavailable));
        next.Enqueue(() => new(HttpStatusCode.OK) { Content = JsonContent.Create(new { outcome = "NotAvailable", reason = "state" }) });
        using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            b.UseSetting("ConnectionStrings:MatchingDatabase", "Host=unused;Database=unused;Username=unused");
            b.UseSetting("Matching:ReplacementAuthority:Enabled", "true");
            b.UseSetting("TripReplacementAuthority:BaseUrl", "http://trip.test/");
            b.UseSetting("TripReplacementAuthority:BearerToken", "test-only");
            b.UseSetting("DriverReservationAuthority:BaseUrl", "http://driver.test/");
            b.UseSetting("DriverReservationAuthority:BearerToken", "test-only");
            b.ConfigureServices(services =>
            {
                services.RemoveAll<DriverAuthorityCircuitBreaker>();
                services.AddSingleton(breaker);
                services.AddHttpClient("DriverReservationAuthority").ConfigurePrimaryHttpMessageHandler(() =>
                    new Handler(_ => Task.FromResult(next.Dequeue()())));
            });
        });
        var authority = factory.Services.GetRequiredService<IDriverReservationAuthority>();
        Assert.IsType<HttpDriverReservationAuthority>(authority);
        using var scope = factory.Services.CreateScope();
        Assert.Same(breaker, scope.ServiceProvider.GetRequiredService<DriverAuthorityCircuitBreaker>());
        var id = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "registered", Guid.NewGuid(), 0);
        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await authority.ReserveAsync(id, default));
        Assert.True(breaker.IsOpen);
        clock.Advance(TimeSpan.FromSeconds(10));
        await authority.ReserveAsync(id, default);
        Assert.True(breaker.IsOpen);
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.IsType<ReservationReserveReply.NotAvailable>(await authority.ReserveAsync(id, default));
        Assert.False(breaker.IsOpen);
        Assert.True(breaker.TryEnter(out var admission, out _));
        admission!.Dispose();
        admission.Failure();
        Assert.False(breaker.IsOpen);
        Assert.Empty(next);
    }

    [Fact]
    public void Older_failure_and_repeated_disposal_cannot_override_a_recovered_generation()
    {
        var clock = new ManualTimeProvider(DateTimeOffset.UnixEpoch);
        var breaker = new DriverAuthorityCircuitBreaker(clock, 1);
        Assert.True(breaker.TryEnter(out var old, out _));
        Assert.True(breaker.TryEnter(out var oldFailure, out _));
        Assert.True(breaker.TryEnter(out var opening, out _));
        opening!.Failure();
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.True(breaker.TryEnter(out var probe, out _));
        old!.Dispose();
        Assert.False(breaker.TryEnter(out _, out _));
        probe!.Success();
        oldFailure!.Failure();
        old.Failure();
        probe.Dispose();
        Assert.False(breaker.IsOpen);
        Assert.True(breaker.TryEnter(out var current, out _));
        current!.Success();
    }
    [Theory]
    [InlineData("success")]
    [InlineData("failure")]
    [InlineData("cancel")]
    public async Task Stale_http_completion_cannot_change_newer_cooldown_or_probe(string completion)
    {
        var clock = new ManualTimeProvider(DateTimeOffset.UnixEpoch);
        var breaker = new DriverAuthorityCircuitBreaker(clock, 1);
        var responses = Enumerable.Range(0, 4).Select(_ => new TaskCompletionSource<HttpResponseMessage>(
            TaskCreationOptions.RunContinuationsAsynchronously)).ToArray();
        var calls = 0;
        var factory = new Factory(new Handler(_ => responses[Interlocked.Increment(ref calls) - 1].Task));
        var authority = new HttpDriverReservationAuthority(factory, breaker: breaker);
        var id = new ClaimedAttempt(Guid.NewGuid(), 0, 0, "generation", Guid.NewGuid(), 0);
        using var cancel = new CancellationTokenSource();
        var old = authority.ReserveAsync(id, cancel.Token);
        var newer = authority.ReserveAsync(id, default);
        responses[1].SetResult(new(HttpStatusCode.ServiceUnavailable));
        await newer;
        Assert.True(breaker.IsOpen);

        if (completion == "success")
        {
            responses[0].SetResult(Success(id));
            await old;
            Assert.True(breaker.IsOpen);
            Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await authority.ReserveAsync(id, default));
            Assert.Equal(2, calls);
        }
        clock.Advance(TimeSpan.FromSeconds(10));
        var probe = authority.ReserveAsync(id, default);
        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await authority.ReserveAsync(id, default));
        Assert.Equal(3, calls);
        if (completion == "failure")
        {
            responses[0].SetResult(new(HttpStatusCode.ServiceUnavailable));
            await old;
        }
        else if (completion == "cancel")
        {
            cancel.Cancel();
            responses[0].SetCanceled(cancel.Token);
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => old);
        }
        // Still only one half-open owner after any stale completion.
        var blocked = authority.ReserveAsync(id, default);
        Assert.Equal(3, calls);
        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await blocked);
        responses[2].SetResult(Success(id));
        Assert.IsType<ReservationReserveReply.Reserved>(await probe);
        Assert.False(breaker.IsOpen);
        var current = authority.ReserveAsync(id, default);
        Assert.Equal(4, calls);
        responses[3].SetResult(new(HttpStatusCode.ServiceUnavailable));
        await current;
        Assert.True(breaker.IsOpen);
    }

    private static HttpResponseMessage Success(ClaimedAttempt id) => new(HttpStatusCode.OK)
    {
        Content = JsonContent.Create(new { outcome = "Reserved", id.DriverId, id.TripId, id.ReservationId, version = 1 })
    };
    private sealed class Handler(Func<HttpRequestMessage, Task<HttpResponseMessage>> respond) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) => respond(request);
    }
    private sealed class CanceledHandler : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) =>
            Task.FromCanceled<HttpResponseMessage>(ct);
    }
    private sealed class Factory(HttpMessageHandler handler) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => new(handler, false) { BaseAddress = new("http://driver.test") };
    }
}
