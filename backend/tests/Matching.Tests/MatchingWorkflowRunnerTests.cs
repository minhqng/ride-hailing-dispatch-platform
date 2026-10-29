using System.Globalization;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using StackExchange.Redis;

namespace Matching.Tests;

// Production runner over real PostgreSQL/Redis. Driver authority is a typed
// stub: the exact Driver database proof lives in DriverMatching.Integration.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingWorkflowRunnerTests(MatchingPostgresFixture pg, MatchingRedisFixture redis)
    : IClassFixture<MatchingRedisFixture>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);
    private static ProgressiveMatchingPolicy Policy => new("runner-test-v1",
        MatchingPolicy.Default with { RadiusMeters = 500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 1500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 1, MaxDiscoveryScan = 20 });
    private DbContextOptions<MatchingDbContext> Options => new DbContextOptionsBuilder<MatchingDbContext>()
        .UseNpgsql(pg.ConnectionString).Options;
    private static MatchingOrdinaryOptions RunnerOptions => new()
    {
        Enabled = true, PollMilliseconds = 1000, BatchSize = 20, MaxStartsPerPass = 20, PassBudgetSeconds = 30
    };

    private ProgressiveMatchingService Workflow(ICandidateStartGate? gate = null) => new(Options,
        new CandidateDiscoveryAdapter(redis.Mux), gate ?? new Permit(), clock);
    private MatchingWorkflowRunner Runner(IDriverReservationAuthority authority, ICandidateStartGate? gate = null) =>
        new(Workflow(gate), new MatchingReservationExecutionService(Options,
            new MatchingAttemptClaimService(Options, clock), authority, gate ?? new Permit(), clock), RunnerOptions);

    private async Task<Guid> AcceptedAsync()
    {
        await redis.FlushAsync();
        var trip = Guid.NewGuid();
        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            Slice2Builders.T0, "runner-correlation", "create-ride", trip.ToString("D"), 1,
            new(trip, 0, Lat, Lon));
        var outcome = await new RideRequestedIntakeService(Options, Policy, clock).AcceptAsync(message);
        Assert.True(outcome.AckEligible);
        return trip;
    }

    private async Task SeedDriverAsync(string driver, double northMeters)
    {
        await redis.Db.GeoAddAsync(CandidateDiscoveryAdapter.CandidatesGeoKey, Lon,
            Lat + northMeters / 111320, driver);
        await redis.Db.HashSetAsync(CandidateDiscoveryAdapter.MetaKey(driver),
        [
            new("derivedStatus", "AVAILABLE"), new("aggregateVersion", "7"),
            new("capturedAt", Slice2Builders.T0.UtcDateTime.AddSeconds(-10).ToString("O", CultureInfo.InvariantCulture))
        ]);
    }

    [Fact]
    public async Task RecoverableScanPagesEveryWaitingRoundWithoutStarvation()
    {
        var trips = new List<Guid>();
        for (var index = 0; index < 5; index++) trips.Add(await AcceptedAsync());
        var service = Workflow();

        var seen = new List<(Guid TripId, int MatchingRound)>();
        MatchingScanCursor? cursor = null;
        do
        {
            var page = await service.ListRecoverablePageAsync(cursor, 2);
            seen.AddRange(page.Rounds.Select(round => (round.TripId, round.MatchingRound)));
            cursor = page.Next;
        } while (cursor is not null);

        // One Trip may legitimately own multiple rounds; identity is the pair.
        foreach (var trip in trips) Assert.Single(seen.Where(value => value.TripId == trip));
        Assert.Equal(seen.Count, seen.Distinct().Count());
    }

    [Fact]
    public async Task RunnerReservesFirstEligibleDriverAndDoesNotStartTheRoundAgain()
    {
        var trip = await AcceptedAsync();
        await SeedDriverAsync("runner-near", 100);
        var authority = new ScriptedAuthority { Reserve = id => new ReservationReserveReply.Reserved(
            id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1) };
        var runner = Runner(authority);

        var pass = await runner.RunOnceAsync(trip, 0);
        Assert.Equal(MatchingPassKind.Progressed, pass.Kind);
        Assert.Contains("reserved", pass.Reason);
        Assert.Single(authority.Reserves);

        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("RESERVED", state.RoundStatus);
        Assert.Equal(MatchingAttemptStatuses.Reserved, Assert.Single(state.Attempts).Status);
        Assert.Equal(MatchingPassKind.Terminal, (await runner.RunOnceAsync(trip, 0)).Kind);
        Assert.Single(authority.Reserves);
    }

    [Fact]
    public async Task RunnerAdvancesOnlyAfterConclusiveRejectionAndReservesNextStage()
    {
        var trip = await AcceptedAsync();
        await SeedDriverAsync("runner-near", 100);
        await SeedDriverAsync("runner-far", 1000);
        var authority = new ScriptedAuthority
        {
            Reserve = id => id.DriverId == "runner-near"
                ? new ReservationReserveReply.DefinitivelyRejected(id.DriverId, id.TripId, id.ReservationId,
                    id.ObservedDriverVersion, "not-available")
                : new ReservationReserveReply.Reserved(id.DriverId, id.TripId, id.ReservationId,
                    id.ObservedDriverVersion + 1)
        };
        var pass = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Progressed, pass.Kind);
        Assert.Equal(2, authority.Reserves.Count);
        Assert.Equal(new[] { "runner-near", "runner-far" }, authority.Reserves.Select(x => x.DriverId));
        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("RESERVED", state.RoundStatus);
        Assert.Equal(1, state.StageNo);
        Assert.Equal(new[] { MatchingAttemptStatuses.Rejected, MatchingAttemptStatuses.Reserved },
            state.Attempts.Select(a => a.Status));
    }

    [Fact]
    public async Task RunnerTerminatesNoDriverOnlyAfterAllThreeStagesAreExhausted()
    {
        var trip = await AcceptedAsync();
        var authority = new ScriptedAuthority();
        var pass = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Terminal, pass.Kind);
        Assert.Equal("no-driver", pass.Reason);
        Assert.Empty(authority.Reserves);
        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("NO_DRIVER", state.RoundStatus);
        Assert.Equal(2, state.StageNo);
        Assert.Equal(new[] { "EXHAUSTED", "EXHAUSTED", "EXHAUSTED" }, state.Stages.Select(s => s.Status));
        await using var db = new MatchingDbContext(Options);
        var outbox = await db.MatchingOutbox.SingleAsync(x => x.TripId == trip && x.MessageType == "MatchingFailed");
        Assert.Equal("MatchingFailed", outbox.MessageType);
        Assert.Equal("PENDING", outbox.DeliveryState);
    }

    [Fact]
    public async Task RunnerReconcilesCrashInFlightAttemptWithoutASecondReserve()
    {
        var trip = await AcceptedAsync();
        await SeedDriverAsync("runner-crash", 100);
        var workflow = Workflow();
        var opened = (await workflow.OpenStageAsync(trip, 0, 0)).State!;
        var attempt = Assert.Single(opened.Attempts);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await new MatchingAttemptClaimService(Options, clock)
            .TryClaimAsync(trip, 0, 0));

        var authority = new ScriptedAuthority
        {
            Query = id => new ReservationQueryReply.CurrentlyOwned(id.DriverId, id.TripId, id.ReservationId,
                id.ObservedDriverVersion + 1)
        };
        var pass = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Progressed, pass.Kind);
        Assert.Contains("reconcile", pass.Reason);
        Assert.Empty(authority.Reserves);
        Assert.Single(authority.Queries);
        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("RESERVED", state.RoundStatus);
        Assert.Equal(MatchingAttemptStatuses.Reserved, Assert.Single(state.Attempts).Status);
        Assert.Equal(attempt.ReservationId, Assert.Single(state.Attempts).ReservationId);
    }

    [Fact]
    public async Task RunnerStartsNothingWhenTripPermissionIsDenied()
    {
        var trip = await AcceptedAsync();
        await SeedDriverAsync("runner-denied", 100);
        var authority = new ScriptedAuthority();
        var pass = await Runner(authority, new Deny()).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Waiting, pass.Kind);
        Assert.Empty(authority.Reserves);
        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("PROCESSING", state.RoundStatus);
        Assert.Empty(state.Attempts);
    }

    private sealed class Permit : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) =>
            Task.FromResult(CandidateStartVerdict.Permitted);
    }

    private sealed class Deny : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) =>
            Task.FromResult(CandidateStartVerdict.NotPermitted);
    }

    private sealed class ScriptedAuthority : IDriverReservationAuthority
    {
        public Func<ClaimedAttempt, ReservationReserveReply>? Reserve { get; init; }
        public Func<ClaimedAttempt, ReservationQueryReply>? Query { get; init; }
        public List<ClaimedAttempt> Reserves { get; } = [];
        public List<ClaimedAttempt> Queries { get; } = [];

        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct)
        {
            Reserves.Add(identity);
            return Task.FromResult(Reserve?.Invoke(identity)
                ?? new ReservationReserveReply.DependencyUnavailable("not-scripted"));
        }

        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct)
        {
            Queries.Add(identity);
            return Task.FromResult(Query?.Invoke(identity)
                ?? new ReservationQueryReply.NotObserved(identity.DriverId, identity.TripId, identity.ReservationId));
        }
    }
}
