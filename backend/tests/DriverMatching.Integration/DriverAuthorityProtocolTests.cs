extern alias DriverSvc;
extern alias MatchingSvc;

using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class DriverAuthorityProtocolTests(ReservationReconciliationFixture fixture)
{
    [Fact]
    public async Task Malformed_reply_after_real_commit_opens_breaker_and_reconciles_original_reservation()
    {
        var id = (await fixture.SeedAsync())[0];
        var real = new ReservationAuthorityAdapter(fixture.DriverOptions);
        var clock = new Clock();
        var breaker = new DriverAuthorityCircuitBreaker(clock, 1);
        var sends = new List<Guid>();
        var handler = new Handler(async (request, ct) =>
        {
            if (request.Method == HttpMethod.Post)
            {
                using var body = JsonDocument.Parse(await request.Content!.ReadAsStringAsync(ct));
                sends.Add(body.RootElement.GetProperty("reservationId").GetGuid());
                Assert.IsType<ReservationReserveReply.Reserved>(await real.ReserveRealAsync(id, ct));
                return new(HttpStatusCode.OK) { Content = new StringContent("{broken-after-real-commit") };
            }
            Assert.Contains(id.ReservationId.ToString("D"), request.RequestUri!.ToString());
            var evidence = Assert.IsType<ReservationQueryReply.CurrentlyOwned>(await real.QueryRealAsync(id, ct));
            return new(HttpStatusCode.OK)
            {
                Content = JsonContent.Create(new { kind = "CurrentlyOwned", evidence.DriverId,
                    evidence.TripId, evidence.ReservationId, evidence.Version })
            };
        });
        var http = new HttpDriverReservationAuthority(new Factory(handler), breaker: breaker);
        var execution = new MatchingReservationExecutionService(fixture.MatchingOptions,
            new MatchingAttemptClaimService(fixture.MatchingOptions, TimeProvider.System), http,
            new TestCandidateStartGate(), TimeProvider.System);
        Assert.Equal(AttemptExecutionKind.DependencyUnavailable,
            (await execution.StartAsync(id.TripId, id.MatchingRound, id.Ordinal)).Kind);
        Assert.True(breaker.IsOpen);
        await using (var db = new MatchingDbContext(fixture.MatchingOptions))
        {
            var attempt = await db.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId && a.Ordinal == id.Ordinal);
            Assert.Equal("UNKNOWN", attempt.Status);
            Assert.Equal(id.ReservationId, attempt.ReservationId);
        }
        Assert.Equal(AttemptExecutionKind.DependencyUnavailable,
            (await execution.ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal, true)).Kind);
        clock.Advance();
        Assert.Equal(AttemptExecutionKind.Reserved,
            (await execution.ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal, true)).Kind);
        Assert.False(breaker.IsOpen);
        Assert.Equal(id.ReservationId, Assert.Single(sends));
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        Assert.Equal(id.ReservationId, (await driver.Drivers.SingleAsync(d => d.DriverId == id.DriverId)).ReservationId);
        Assert.Equal(1, await driver.ReservationHistory.CountAsync(h => h.DriverId == id.DriverId));
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var final = await matching.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId && a.Ordinal == id.Ordinal);
        Assert.Equal("RESERVED", final.Status);
        Assert.Equal(id.ReservationId, final.ReservationId);
    }

    private sealed class Clock : TimeProvider
    {
        private DateTimeOffset now = DateTimeOffset.UnixEpoch;
        public void Advance() => now += TimeSpan.FromSeconds(10);
        public override DateTimeOffset GetUtcNow() => now;
    }
    private sealed class Handler(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> send) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) => send(request, ct);
    }
    private sealed class Factory(HttpMessageHandler handler) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => new(handler, false) { BaseAddress = new("http://driver.test") };
    }
}
