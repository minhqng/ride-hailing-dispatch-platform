using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Matching.Messaging;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class ReplacementTransportTests(MatchingPostgresFixture pg)
{
    private static readonly DateTimeOffset T0 = new(2026, 10, 25, 0, 0, 0, TimeSpan.Zero);
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);

    private DbContextOptions<MatchingDbContext> Options => new DbContextOptionsBuilder<MatchingDbContext>()
        .UseNpgsql(pg.ConnectionString).Options;

    private MatchingRoundService Rounds() => new(Options,
        StubDiscoverySource.Fixed(Slice2Builders.Discovered(null, Slice2Builders.Raw("old-driver", 30))),
        MatchingPolicy.Default, clock);

    private async Task<ClaimedAttempt> SeedReservedAsync(int round = 4)
    {
        var created = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(
            await Rounds().GetOrCreateAsync(Guid.NewGuid(), round, 10, 106));
        var attempt = Assert.Single(created.Attempts);
        await using var db = new MatchingDbContext(Options);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE matching_attempts SET status = 'RESERVED', updated_at = {T0.UtcDateTime}
            WHERE trip_id = {created.TripId} AND matching_round = {round} AND ordinal = {attempt.Ordinal}
            """);
        return new(created.TripId, round, attempt.Ordinal, attempt.DriverId,
            attempt.ReservationId, attempt.ObservedDriverVersion);
    }

    private static MessageEnvelopeV1<RideRequested> Message(ClaimedAttempt old, int newRound,
        long tripVersion, Guid source) => new(Guid.NewGuid(), "RideRequested", 1, T0,
        "replacement-correlation", source.ToString("D"), old.TripId.ToString("D"), tripVersion,
        new(old.TripId, newRound, 10, 106));

    private sealed class GrantingAuthority(DateTime releasedAt) : ITripReplacementAuthority
    {
        public ReplacementRoundRequest? Seen { get; private set; }
        public bool Deny { get; set; }
        public bool Unavailable { get; set; }
        public DateTime ReleasedAt { get; set; } = releasedAt;

        public Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct)
        {
            Seen = request;
            if (Unavailable) return Task.FromResult(ReplacementAuthorityCheck.Unavailable);
            if (Deny) return Task.FromResult(ReplacementAuthorityCheck.Denied);
            return Task.FromResult(ReplacementAuthorityCheck.Grant(new ReplacementRoundPermission(request,
                new ExactReleaseObservation(request.SupersededAttempt, ReleasedAt))));
        }
    }

    private sealed class DriverEvidence(DateTime releasedAt) : IDriverReservationAuthority
    {
        public DateTime ReleasedAt { get; set; } = releasedAt;
        public ReservationQueryReply Reply { get; set; } = null!;

        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct) =>
            Task.FromResult(Reply ?? new ReservationQueryReply.HistoricallyReleased(id.DriverId,
                id.TripId, id.ReservationId, ReleasedAt));

        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt id, CancellationToken ct) =>
            throw new InvalidOperationException("Replacement evidence cannot reserve.");
    }

    private (MatchingReplacementHandler Handler, GrantingAuthority Authority, DriverEvidence Driver)
        Handler(DateTime releasedAt)
    {
        var authority = new GrantingAuthority(releasedAt);
        var driver = new DriverEvidence(releasedAt);
        var intake = new RideRequestedIntakeService(Options, ProgressiveMatchingPolicy.Default, clock,
            authority, new RescueCleanupObserver(driver));
        return (new MatchingReplacementHandler(Options, intake), authority, driver);
    }

    [Fact]
    public async Task Consumer_admits_exactly_one_replacement_and_replays_the_same_receipt()
    {
        var old = await SeedReservedAsync();
        var source = Guid.NewGuid();
        var releasedAt = T0.UtcDateTime.AddMinutes(1);
        var (handler, authority, _) = Handler(releasedAt);
        var message = Message(old, 5, 11, source);

        await handler.HandleAsync(message, default);
        Assert.NotNull(authority.Seen);
        Assert.Equal(old, authority.Seen!.SupersededAttempt);
        Assert.Equal(11, authority.Seen.TripAuthorityVersion);

        await using (var db = new MatchingDbContext(Options))
        {
            Assert.Equal(2, await db.MatchingRounds.CountAsync(x => x.TripId == old.TripId));
            Assert.True(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
            var input = await db.MatchingInputs.AsNoTracking().SingleAsync(x => x.TripId == old.TripId);
            Assert.Equal(5, input.MatchingRound);
            Assert.NotNull(input.RescueAdmissionJson);
            var permission = JsonSerializer.Deserialize<ReplacementRoundPermission>(input.RescueAdmissionJson!,
                new JsonSerializerOptions(JsonSerializerDefaults.Web));
            Assert.Equal(old, permission!.Request.SupersededAttempt);
            Assert.Equal(releasedAt, permission.Cleanup.ReleasedAt);
            Assert.Single(await db.MatchingReceipts.Where(x => x.TripId == old.TripId).ToListAsync());
        }

        // Same transport identity: no second round, no second receipt, no second
        // remote authorization call once the durable receipt is visible.
        await handler.HandleAsync(message, default);
        await using var replay = new MatchingDbContext(Options);
        Assert.Equal(2, await replay.MatchingRounds.CountAsync(x => x.TripId == old.TripId));
        Assert.Single(await replay.MatchingReceipts.Where(x => x.TripId == old.TripId).ToListAsync());
    }

    [Fact]
    public async Task Consumer_denies_authority_or_cleanup_disagreement_without_a_round()
    {
        var old = await SeedReservedAsync();
        var releasedAt = T0.UtcDateTime.AddMinutes(1);
        var (handler, authority, driver) = Handler(releasedAt);
        var message = Message(old, 5, 11, Guid.NewGuid());

        authority.Deny = true;
        var denied = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.DomainConflict, denied.Failure);
        await using (var db = new MatchingDbContext(Options))
            Assert.False(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));

        authority.Deny = false;
        driver.ReleasedAt = releasedAt.AddTicks(1);
        var mismatch = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.DomainConflict, mismatch.Failure);
        await using (var db = new MatchingDbContext(Options))
            Assert.False(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
    }

    [Fact]
    public async Task Transient_authority_or_cleanup_unavailability_is_retried_not_permanently_rejected()
    {
        var old = await SeedReservedAsync();
        var releasedAt = T0.UtcDateTime.AddMinutes(1);
        var (handler, authority, driver) = Handler(releasedAt);
        var message = Message(old, 5, 11, Guid.NewGuid());

        authority.Unavailable = true;
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.TransientDependency, error.Failure);
        await AssertNoReplacementEffectAsync(old);

        authority.Unavailable = false;
        driver.Reply = new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence");
        error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(message, default));
        Assert.Equal(FailureClass.TransientDependency, error.Failure);
        await AssertNoReplacementEffectAsync(old);

        // The same transport identity still admits once the dependency recovers.
        driver.Reply = null!;
        await handler.HandleAsync(message, default);
        await using var db = new MatchingDbContext(Options);
        Assert.True(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
        Assert.Single(await db.MatchingReceipts.Where(x => x.TripId == old.TripId).ToListAsync());
    }

    private async Task AssertNoReplacementEffectAsync(ClaimedAttempt old)
    {
        await using var db = new MatchingDbContext(Options);
        Assert.False(await db.MatchingRounds.AnyAsync(x => x.TripId == old.TripId && x.MatchingRound == 5));
        Assert.False(await db.MatchingReceipts.AnyAsync(x => x.TripId == old.TripId));
    }

    [Fact]
    public async Task Consumer_requires_one_exact_reserved_old_attempt_and_a_guid_causation()
    {
        var missing = new ClaimedAttempt(Guid.NewGuid(), 4, 0, "old-driver", Guid.NewGuid(), 7);
        var (handler, _, _) = Handler(T0.UtcDateTime);
        var noAttempt = Message(missing, 5, 11, Guid.NewGuid());
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(noAttempt, default));
        Assert.Equal(FailureClass.TransientDependency, error.Failure);

        var old = await SeedReservedAsync();
        var badCausation = Message(old, 5, 11, Guid.NewGuid()) with { CausationId = "not-a-guid" };
        error = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(badCausation, default));
        Assert.Equal(FailureClass.PermanentSchema, error.Failure);
    }

    [Fact]
    public async Task Http_authority_adapters_map_grant_and_exact_driver_evidence()
    {
        var old = new ClaimedAttempt(Guid.NewGuid(), 4, 0, "driver-7", Guid.NewGuid(), 9);
        var source = Guid.NewGuid();
        var request = new ReplacementRoundRequest(old, 5, source, 12);
        var releasedAt = T0.UtcDateTime.AddMinutes(2);

        var handler = new StubHandler(async http =>
        {
            var path = http.RequestUri!.AbsolutePath;
            if (path.EndsWith("/replacement-authority/check", StringComparison.Ordinal))
            {
                var posted = await http.Content!.ReadFromJsonAsync<ReplacementRoundRequest>(
                    new JsonSerializerOptions(JsonSerializerDefaults.Web));
                Assert.Equal(request, posted);
                return Json(new
                {
                    permitted = true,
                    permission = new ReplacementRoundPermission(posted!,
                        new ExactReleaseObservation(old, releasedAt)),
                    reason = (string?)null
                });
            }
            if (path.EndsWith("/internal/driver/reservations/reserve", StringComparison.Ordinal))
            {
                var posted = await http.Content!.ReadFromJsonAsync<DriverRuntimeCommand>(
                    new JsonSerializerOptions(JsonSerializerDefaults.Web));
                Assert.Equal(old.ReservationId, posted!.OperationId);
                Assert.Equal(old.ReservationId, posted.ReservationId);
                Assert.Equal(old.TripId, posted.TripId);
                Assert.Equal(old.DriverId, posted.DriverId);
                Assert.Equal(old.ObservedDriverVersion, posted.ExpectedVersion);
                Assert.Equal(old.MatchingRound, posted.MatchingRound);
                return Json(new
                {
                    outcome = "Reserved", driverId = old.DriverId, tripId = old.TripId,
                    reservationId = old.ReservationId, version = old.ObservedDriverVersion + 1
                });
            }
            Assert.Equal($"/internal/driver/reservations/{old.ReservationId:D}", path);
            Assert.Contains($"driverId={old.DriverId}", http.RequestUri.Query);
            Assert.Contains($"tripId={old.TripId:D}", http.RequestUri.Query);
            return Json(new
            {
                kind = "HistoricallyReleased", driverId = old.DriverId, tripId = old.TripId,
                reservationId = old.ReservationId, releasedAt
            });
        });

        var trip = new HttpTripReplacementAuthority(new StubFactory(handler));
        var granted = await trip.CheckAsync(request, default);
        Assert.Equal(ReplacementAuthorityState.Granted, granted.State);
        Assert.Equal(request, granted.Permission!.Request);
        Assert.Equal(old, granted.Permission.Cleanup.Identity);

        var driver = new HttpDriverReservationAuthority(new StubFactory(handler));
        var evidence = Assert.IsType<ReservationQueryReply.HistoricallyReleased>(
            await driver.QueryAsync(old, default));
        Assert.Equal(releasedAt, evidence.ReleasedAt);
        var reserved = Assert.IsType<ReservationReserveReply.Reserved>(
            await driver.ReserveAsync(old, default));
        Assert.Equal(old.ReservationId, reserved.ReservationId);
        Assert.Equal(old.ObservedDriverVersion + 1, reserved.Version);
    }

    [Fact]
    public async Task Http_reserve_transport_requires_an_exact_bound_reply()
    {
        var old = new ClaimedAttempt(Guid.NewGuid(), 4, 0, "driver-7", Guid.NewGuid(), 9);

        var mismatched = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new
            {
                outcome = "Reserved", driverId = "other-driver", tripId = old.TripId,
                reservationId = old.ReservationId, version = old.ObservedDriverVersion + 1
            })))));
        Assert.IsType<ReservationReserveReply.ContradictoryIdentity>(
            await mismatched.ReserveAsync(old, default));

        var staleDenial = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new
            {
                outcome = "DefinitivelyRejected", driverId = old.DriverId, tripId = old.TripId,
                reservationId = old.ReservationId, expectedVersion = old.ObservedDriverVersion + 1,
                reason = "not-available"
            })))));
        Assert.IsType<ReservationReserveReply.ContradictoryIdentity>(
            await staleDenial.ReserveAsync(old, default));

        var unavailable = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadGateway)))));
        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(
            await unavailable.ReserveAsync(old, default));

        var missing = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound)))));
        Assert.IsType<ReservationReserveReply.NotFound>(await missing.ReserveAsync(old, default));

        var invalid = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadRequest)))));
        Assert.IsType<ReservationReserveReply.ValidationFailure>(await invalid.ReserveAsync(old, default));
    }

    [Fact]
    public async Task Http_authority_adapters_fail_closed_on_denial_and_transport_errors()
    {
        var old = new ClaimedAttempt(Guid.NewGuid(), 4, 0, "driver-7", Guid.NewGuid(), 9);
        var request = new ReplacementRoundRequest(old, 5, Guid.NewGuid(), 12);

        var denied = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new { permitted = false, permission = (object?)null, reason = "replacement-revoked" })))));
        Assert.Equal(ReplacementAuthorityState.Denied, (await denied.CheckAsync(request, default)).State);

        var invalid = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadRequest)))));
        Assert.Equal(ReplacementAuthorityState.Denied, (await invalid.CheckAsync(request, default)).State);

        var error = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.ServiceUnavailable)))));
        Assert.Equal(ReplacementAuthorityState.Unavailable, (await error.CheckAsync(request, default)).State);

        var unauthorized = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.Unauthorized)))));
        Assert.Equal(ReplacementAuthorityState.Unavailable, (await unauthorized.CheckAsync(request, default)).State);

        var unavailable = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadGateway)))));
        Assert.IsType<ReservationQueryReply.DependencyUnavailable>(
            await unavailable.QueryAsync(old, default));

        // A malformed 200 body is a contract/dependency failure, never a
        // conclusive denial that would permanently reject the command.
        var malformed = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent("not-json", Encoding.UTF8, "application/json")
            }))));
        Assert.IsType<ReservationQueryReply.DependencyUnavailable>(
            await malformed.QueryAsync(old, default));

        var transport = new HttpDriverReservationAuthority(new StubFactory(new StubHandler(_ =>
            throw new HttpRequestException("driver down"))));
        Assert.IsType<ReservationQueryReply.DependencyUnavailable>(
            await transport.QueryAsync(old, default));

        // Claimed permission that does not echo this exact request is an
        // anomaly, not a business denial.
        var otherRequest = request with { NewMatchingRound = request.NewMatchingRound + 1 };
        var inconsistent = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new
            {
                permitted = true,
                permission = new ReplacementRoundPermission(otherRequest,
                    new ExactReleaseObservation(otherRequest.SupersededAttempt, T0.UtcDateTime)),
                reason = (string?)null
            })))));
        Assert.Equal(ReplacementAuthorityState.Unavailable,
            (await inconsistent.CheckAsync(request, default)).State);

        // A success status that claims permission but carries no cleanup
        // evidence is also a contract anomaly.
        var incomplete = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new
            {
                permitted = true,
                permission = new ReplacementRoundPermission(request, null!),
                reason = (string?)null
            })))));
        Assert.Equal(ReplacementAuthorityState.Unavailable,
            (await incomplete.CheckAsync(request, default)).State);

        // A body that omits `permitted` is contract drift, not a denial.
        var missing = new HttpTripReplacementAuthority(new StubFactory(new StubHandler(_ =>
            Task.FromResult(Json(new { reason = "renamed" })))));
        Assert.Equal(ReplacementAuthorityState.Unavailable,
            (await missing.CheckAsync(request, default)).State);

        // Caller cancellation is never converted into a retryable answer.
        var cancelled = new CancellationToken(canceled: true);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => denied.CheckAsync(request, cancelled));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => unavailable.QueryAsync(old, cancelled));
    }

    private static HttpResponseMessage Json(object value) => new(HttpStatusCode.OK)
    {
        Content = new StringContent(JsonSerializer.Serialize(value,
            new JsonSerializerOptions(JsonSerializerDefaults.Web)), Encoding.UTF8, "application/json")
    };

    private sealed class StubHandler(Func<HttpRequestMessage, Task<HttpResponseMessage>> respond)
        : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) =>
            respond(request);
    }

    private sealed class StubFactory(HttpMessageHandler handler) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => new(handler, disposeHandler: false)
        {
            BaseAddress = new Uri("http://authority.test")
        };
    }
}
