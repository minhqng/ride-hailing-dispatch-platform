extern alias DriverSvc;
extern alias MatchingSvc;

using System.Data.Common;
using System.Globalization;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using DriverSvc::Driver.Messaging;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;
using RideHailing.Messaging;
using StackExchange.Redis;

namespace DriverMatching.Integration;

// B-owned contract simulation. Two real PostgreSQL authorities and real Redis;
// the simulated Trip port is not an A Rescue FSM, authenticated adapter or Saga.
[Collection(ReservationReconciliationCollection.Name)]
public sealed class RideRescueHarnessTests(ReservationReconciliationFixture fixture, SharedRedisHost redis)
    : IClassFixture<SharedRedisHost>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;
    private static ProgressiveMatchingPolicy Policy => new("rescue-harness-v1",
        MatchingPolicy.Default with { RadiusMeters = 500, CandidateBudget = 1 },
        MatchingPolicy.Default with { RadiusMeters = 1500, CandidateBudget = 2 },
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 3 });
    private ReservationAuthorityAdapter Authority() => new(fixture.DriverOptions);
    private ReleaseDriverService Release(DbContextOptions<DriverDbContext>? options = null) =>
        new(options ?? fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
    private static ReleaseDriverRequest ReleaseRequest(ClaimedAttempt old) => new(old.DriverId, old.TripId, old.ReservationId, "rescue");
    private static ReplacementRoundRequest Request(ClaimedAttempt old) => new(old, old.MatchingRound + 1, Guid.NewGuid(), 42);
    private static MessageEnvelopeV1<RideRequested> Envelope(ReplacementRoundRequest request) =>
        new(Guid.NewGuid(), "RideRequested", 1, DateTimeOffset.UtcNow, "rescue-harness", request.SourceOperationId.ToString(),
            request.SupersededAttempt.TripId.ToString(), request.TripAuthorityVersion,
            new(request.SupersededAttempt.TripId, request.NewMatchingRound, Lat, Lon));
    private RideRequestedIntakeService Intake(SimulatedTripAuthority trip, ReservationAuthorityAdapter authority) =>
        new(fixture.MatchingOptions, Policy, TimeProvider.System, trip, new RescueCleanupObserver(authority));
    private ProgressiveMatchingService Workflow(SimulatedTripAuthority trip) =>
        new(fixture.MatchingOptions, new CandidateDiscoveryAdapter(redis.Mux), trip, TimeProvider.System);
    private MatchingReservationExecutionService Execution(SimulatedTripAuthority trip, ReservationAuthorityAdapter authority) =>
        new(fixture.MatchingOptions, new MatchingAttemptClaimService(fixture.MatchingOptions, TimeProvider.System), authority, trip, TimeProvider.System);

    private async Task<ClaimedAttempt> ReservedAsync()
    {
        var old = (await fixture.SeedAsync(1))[0];
        var result = await new ReserveDriverService(fixture.DriverOptions, TimeProvider.System,
            new DeferredDriverReservationProjection()).ReserveAsync(new(old.DriverId, old.TripId, old.ReservationId,
                old.ObservedDriverVersion, new DriverEventLineage(old.MatchingRound, "rescue-harness", "old-reserve")));
        Assert.IsType<ReserveDriverOutcome.Reserved>(result);
        return old;
    }

    private async Task<string> CandidateAsync(Guid trip)
    {
        await redis.FlushAsync();
        var id = $"rescue-new-{trip:N}";
        await using var db = new DriverDbContext(fixture.DriverOptions);
        db.Drivers.Add(DriverRecord.Available(id, 3, DateTime.UtcNow));
        await db.SaveChangesAsync();
        await redis.Db.GeoAddAsync(redis.GeoKey, Lon, Lat, id);
        await redis.Db.HashSetAsync(redis.MetaKey(id), [new("derivedStatus", "AVAILABLE"), new("aggregateVersion", "3"),
            new("capturedAt", DateTime.UtcNow.AddSeconds(-1).ToString("O", CultureInfo.InvariantCulture))]);
        return id;
    }

    [Fact]
    public async Task SimulatedTrip_ReleaseCommitResponseLost_BlocksReplacementUntilExactReconciliation_ThenReservesSameTrip()
    {
        var old = await ReservedAsync();
        var candidate = await CandidateAsync(old.TripId);
        var request = Request(old);
        var message = Envelope(request);
        var trip = new SimulatedTripAuthority();
        var authority = Authority();
        var intake = Intake(trip, authority);
        var lostOptions = new DbContextOptionsBuilder<DriverDbContext>(fixture.DriverOptions)
            .AddInterceptors(new ReleaseCommitLoss()).Options;
        Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(await Release(lostOptions).ReleaseAsync(ReleaseRequest(old)));
        // Commit is real, but the simulated workflow has not observed it and cannot grant.
        await using (var db = new DriverDbContext(fixture.DriverOptions))
            Assert.NotNull((await db.ReservationHistory.SingleAsync(h => h.ReservationId == old.ReservationId)).ReleasedAt);
        Assert.False((await intake.AcceptReplacementAsync(message, request)).AckEligible);
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await Execution(trip, authority).StartAsync(old.TripId, request.NewMatchingRound, 0)).Kind);
        Assert.Empty(authority.Reserves);
        await AssertNoReplacementAsync(old);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        trip.Grant = new(request, proof);
        Assert.Equal(IntakeKind.Accepted, (await intake.AcceptReplacementAsync(message, request)).Kind);
        var state = (await Workflow(trip).OpenStageAsync(old.TripId, request.NewMatchingRound, 0)).State!;
        var attempt = Assert.Single(state.Attempts);
        Assert.Equal(candidate, attempt.DriverId);
        Assert.NotEqual(old.ReservationId, attempt.ReservationId);
        Assert.Equal(AttemptExecutionKind.Reserved, (await Execution(trip, authority).StartAsync(old.TripId, request.NewMatchingRound, attempt.Ordinal)).Kind);
        Assert.Single(authority.Reserves);
        Assert.All(authority.Reserves, r => Assert.Equal(old.TripId, r.TripId));
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var row = await driver.Drivers.SingleAsync(d => d.DriverId == candidate);
        Assert.Equal(old.TripId, row.ReservedTripId);
        Assert.Equal(attempt.ReservationId, row.ReservationId);
        Assert.Equal(4, row.Version);
        Assert.Equal(request.NewMatchingRound, (await driver.ReservationHistory.SingleAsync(h => h.ReservationId == attempt.ReservationId)).MatchingRound);
        Assert.Equal(request.NewMatchingRound, (await driver.Outbox.SingleAsync(o => o.ReservationId == attempt.ReservationId)).MatchingRound);
        Assert.Equal(1, await driver.ReservationHistory.CountAsync(h => h.TripId == old.TripId && h.ReleasedAt == null && h.CompletedAt == null));
        var intents = await driver.Outbox.Where(o => o.TripId == old.TripId).OrderBy(o => o.MessageId)
            .Select(o => new { o.MessageId, o.EnvelopeJson }).ToArrayAsync();
        Assert.Equal(3, intents.Length); // old reserve, old release, replacement reserve
        Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var consumed = await authority.ReserveRealAsync(old);
        Assert.IsNotType<ReservationReserveReply.Reserved>(consumed);
        Assert.IsNotType<ReservationReserveReply.ReplaySuccess>(consumed);
        Assert.Equal(IntakeKind.Replay, (await intake.AcceptReplacementAsync(message, request)).Kind);
        var replay = (await Workflow(trip).InspectAsync(old.TripId, request.NewMatchingRound))!;
        Assert.Equal(attempt.ReservationId, Assert.Single(replay.Attempts).ReservationId);
        Assert.Equal(intents, await driver.Outbox.Where(o => o.TripId == old.TripId).OrderBy(o => o.MessageId)
            .Select(o => new { o.MessageId, o.EnvelopeJson }).ToArrayAsync());
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(2, await matching.MatchingRounds.CountAsync(r => r.TripId == old.TripId));
        Assert.Equal(1, await matching.MatchingInputs.CountAsync(r => r.TripId == old.TripId));
        Assert.Equal(1, await matching.MatchingReceipts.CountAsync(r => r.TripId == old.TripId));
        Assert.False(await matching.MatchingOutbox.AnyAsync(r =>
            r.TripId == old.TripId && r.MessageType == "MatchingFailed"));
        // Identity replay survives revocation, while new side effects do not.
        trip.Grant = null;
        Assert.Equal(IntakeKind.Replay, (await intake.AcceptReplacementAsync(message, request)).Kind);
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await Execution(trip, authority).StartAsync(old.TripId, old.MatchingRound, 0)).Kind);
        var staleStart = new DriverTripLifecycleRequest(old.DriverId, old.TripId, old.ReservationId, old.MatchingRound, 4,
            "simulated-trip", Guid.NewGuid());
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityDenied>(await new MarkTripStartedService(fixture.DriverOptions,
            TimeProvider.System, new DeferredDriverReservationProjection(), trip).StartAsync(staleStart));
        Assert.Equal(attempt.ReservationId, (await driver.Drivers.AsNoTracking().SingleAsync(d => d.DriverId == candidate)).ReservationId);
        // Simulate A accepting the new assignment: the current exact context can
        // start, while the old Driver's command remains denied by that authority.
        trip.Grant = new(request, proof);
        trip.CurrentDriver = candidate;
        trip.CurrentReservation = attempt.ReservationId;
        var lifecycleService = new MarkTripStartedService(fixture.DriverOptions, TimeProvider.System,
            new DeferredDriverReservationProjection(), trip);
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityDenied>(await lifecycleService.StartAsync(staleStart));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(await lifecycleService.StartAsync(new(candidate, old.TripId,
            attempt.ReservationId, request.NewMatchingRound, 4, "simulated-trip", Guid.NewGuid())));
    }

    [Theory]
    [InlineData("currently-owned")]
    [InlineData("not-observed")]
    [InlineData("wrong-driver")]
    [InlineData("wrong-trip")]
    [InlineData("wrong-reservation")]
    [InlineData("unavailable")]
    [InlineData("on-trip")]
    [InlineData("completed")]
    public async Task SimulatedTrip_InconclusiveOrWrongCleanupCannotAdmitReplacement(string scenario)
    {
        var old = await ReservedAsync();
        var authority = Authority();
        if (scenario is "on-trip" or "completed")
        {
            var lifecycle = new SimulatedTripAuthority { AllowLifecycle = true };
            Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripStartedService(fixture.DriverOptions,
                TimeProvider.System, new DeferredDriverReservationProjection(), lifecycle).StartAsync(
                    new(old.DriverId, old.TripId, old.ReservationId, old.MatchingRound, 4, "simulated-trip", Guid.NewGuid())));
            if (scenario == "completed")
                Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripCompletedService(fixture.DriverOptions,
                    TimeProvider.System, new DeferredDriverReservationProjection(), lifecycle).CompleteAsync(
                        new(old.DriverId, old.TripId, old.ReservationId, old.MatchingRound, 5, "simulated-trip", Guid.NewGuid())));
            Assert.IsNotType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
            var durableLifecycle = await authority.QueryService.QueryAsync(new(old.DriverId, old.TripId, old.ReservationId));
            if (scenario == "completed") Assert.IsType<QueryReservationOutcome.HistoricallyCompleted>(durableLifecycle);
            else Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(durableLifecycle);
        }
        if (scenario.StartsWith("wrong-", StringComparison.Ordinal))
            Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var observed = scenario switch
        {
            "not-observed" or "wrong-reservation" => old with { ReservationId = Guid.NewGuid() },
            "wrong-driver" => old with { DriverId = "foreign-" + old.DriverId },
            "wrong-trip" => old with { TripId = Guid.NewGuid() },
            _ => old
        };
        if (scenario == "unavailable") authority.QueryHook = (_, _) => throw new HttpRequestException("test authority unavailable");
        var request = Request(observed);
        // Even a claimed grant is insufficient without corroborating exact Driver history.
        var trip = new SimulatedTripAuthority { Grant = new(request, new(observed, DateTime.UtcNow)) };
        Assert.Null(await new RescueCleanupObserver(authority).ObserveAsync(observed));
        Assert.False((await Intake(trip, authority).AcceptReplacementAsync(Envelope(request), request)).AckEligible);
        Assert.Empty(authority.Reserves);
        await AssertNoReplacementAsync(old);
    }

    [Fact]
    public async Task SimulatedTrip_ReleasedHistoryWithoutGrant_AndRevokedGrantBeforeReserveStayBlocked()
    {
        var old = await ReservedAsync();
        await CandidateAsync(old.TripId);
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var authority = Authority();
        var request = Request(old);
        var message = Envelope(request);
        var trip = new SimulatedTripAuthority();
        Assert.False((await Intake(trip, authority).AcceptReplacementAsync(message, request)).AckEligible);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        trip.Grant = new(request, proof);
        Assert.True((await Intake(trip, authority).AcceptReplacementAsync(message, request)).AckEligible);
        await Workflow(trip).OpenStageAsync(old.TripId, request.NewMatchingRound, 0);
        trip.Grant = null;
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await Execution(trip, authority).StartAsync(old.TripId, request.NewMatchingRound, 0)).Kind);
        Assert.Empty(authority.Reserves);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.False(await db.ReservationHistory.AnyAsync(h => h.TripId == old.TripId && h.ReleasedAt == null));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task SimulatedTrip_ReleaseBeforeCommitBarrierBlocksReplacement_ThenCommitOrRollbackIsObserved(bool rollback)
    {
        var old = await ReservedAsync();
        var barrier = new ReleaseBeforeCommit(rollback);
        var options = new DbContextOptionsBuilder<DriverDbContext>(fixture.DriverOptions).AddInterceptors(barrier).Options;
        var authority = Authority();
        var request = Request(old);
        var trip = new SimulatedTripAuthority();
        var releaseTask = Release(options).ReleaseAsync(ReleaseRequest(old));
        ReleaseDriverOutcome? outcome = null;
        try
        {
            await barrier.Entered.Task.WaitAsync(TimeSpan.FromSeconds(10));
            Assert.False((await Intake(trip, authority).AcceptReplacementAsync(Envelope(request), request)).AckEligible);
            Assert.Empty(authority.Reserves);
            await AssertNoReplacementAsync(old);
        }
        finally
        {
            barrier.Resume.TrySetResult();
            outcome = await releaseTask.WaitAsync(TimeSpan.FromSeconds(15));
        }
        if (rollback)
        {
            Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(outcome);
            Assert.Null(await new RescueCleanupObserver(authority).ObserveAsync(old));
            Assert.IsType<ReservationQueryReply.CurrentlyOwned>(await authority.QueryRealAsync(old));
        }
        else
        {
            Assert.IsType<ReleaseDriverOutcome.Released>(outcome);
            Assert.NotNull(await new RescueCleanupObserver(authority).ObserveAsync(old));
        }
    }

    [Fact]
    public async Task SimulatedTrip_ConcurrentReplacementWorkersConvergeToOneInputAndAttemptSet()
    {
        var old = await ReservedAsync();
        await CandidateAsync(old.TripId);
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var authority = Authority();
        var request = Request(old);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        var trip = new SimulatedTripAuthority { Grant = new(request, proof), SynchronizePermissions = true };
        var message = Envelope(request);
        var workers = new[] { Intake(trip, authority).AcceptReplacementAsync(message, request), Intake(trip, authority).AcceptReplacementAsync(message, request) };
        var results = await Task.WhenAll(workers).WaitAsync(TimeSpan.FromSeconds(20));
        Assert.All(results, r => Assert.True(r.AckEligible, r.Reason));
        Assert.Single(results, r => r.Kind == IntakeKind.Accepted);
        await Workflow(trip).OpenStageAsync(old.TripId, request.NewMatchingRound, 0);
        var first = (await Workflow(trip).InspectAsync(old.TripId, request.NewMatchingRound))!;
        await Workflow(trip).OpenStageAsync(old.TripId, request.NewMatchingRound, 0);
        Assert.Equal(Assert.Single(first.Attempts).ReservationId,
            Assert.Single((await Workflow(trip).InspectAsync(old.TripId, request.NewMatchingRound))!.Attempts).ReservationId);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(1, await db.MatchingInputs.CountAsync(i => i.TripId == old.TripId));
        Assert.Equal(1, await db.MatchingReceipts.CountAsync(i => i.TripId == old.TripId));
        Assert.Equal(1, await db.MatchingAttempts.CountAsync(i => i.TripId == old.TripId && i.MatchingRound == request.NewMatchingRound));
        Assert.Empty(authority.Reserves);
    }

    [Fact]
    public async Task ProductionIntakeCannotAdmitReplacement_EvenAfterRealRelease()
    {
        var old = await ReservedAsync();
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        Assert.NotNull(await new RescueCleanupObserver(Authority()).ObserveAsync(old));
        var request = Request(old);
        var production = new RideRequestedIntakeService(fixture.MatchingOptions, Policy, TimeProvider.System);
        Assert.False((await production.AcceptReplacementAsync(Envelope(request), request)).AckEligible);
        await AssertNoReplacementAsync(old);
    }

    [Fact]
    public async Task SimulatedTrip_ConflictingAcceptedReplacementLineageCannotReplay()
    {
        var old = await ReservedAsync();
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var authority = Authority();
        var request = Request(old);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        var trip = new SimulatedTripAuthority { Grant = new(request, proof) };
        var intake = Intake(trip, authority);
        var message = Envelope(request);
        Assert.Equal(IntakeKind.Accepted, (await intake.AcceptReplacementAsync(message, request)).Kind);
        var conflicting = request with { SourceOperationId = Guid.NewGuid() };
        var conflictingMessage = message with { CausationId = conflicting.SourceOperationId.ToString("D") };
        Assert.Equal(IntakeKind.Conflict, (await intake.AcceptReplacementAsync(conflictingMessage, conflicting)).Kind);
        Assert.Equal(IntakeKind.Replay, (await intake.AcceptReplacementAsync(message, request)).Kind);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(1, await db.MatchingInputs.CountAsync(i => i.TripId == old.TripId));
        Assert.Equal(1, await db.MatchingReceipts.CountAsync(i => i.TripId == old.TripId));
    }

    [Fact]
    public async Task SimulatedTrip_MatchingIntakeAndStageCommitResponseLoss_ReplayPreservesIdentities()
    {
        var old = await ReservedAsync();
        await CandidateAsync(old.TripId);
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var authority = Authority();
        var request = Request(old);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        var trip = new SimulatedTripAuthority { Grant = new(request, proof) };
        var message = Envelope(request);
        var broken = new DbContextOptionsBuilder<MatchingDbContext>(fixture.MatchingOptions)
            .AddInterceptors(new ReleaseCommitLoss()).Options;
        var intake = new RideRequestedIntakeService(broken, Policy, TimeProvider.System, trip, new RescueCleanupObserver(authority));
        Assert.Equal(IntakeKind.AcceptanceUnknown, (await intake.AcceptReplacementAsync(message, request)).Kind);
        Assert.Equal(IntakeKind.Replay, (await Intake(trip, authority).AcceptReplacementAsync(message, request)).Kind);
        var stageLoss = new DbContextOptionsBuilder<MatchingDbContext>(fixture.MatchingOptions).AddInterceptors(new ReleaseCommitLoss(1)).Options;
        var workflow = new ProgressiveMatchingService(stageLoss, new CandidateDiscoveryAdapter(redis.Mux), trip, TimeProvider.System);
        await Assert.ThrowsAsync<PostgresException>(() => workflow.OpenStageAsync(old.TripId, request.NewMatchingRound, 0));
        var committed = (await Workflow(trip).InspectAsync(old.TripId, request.NewMatchingRound))!;
        var reservation = Assert.Single(committed.Attempts).ReservationId;
        Assert.NotEqual(old.ReservationId, reservation);
        Assert.Equal("REPLAY", (await Workflow(trip).OpenStageAsync(old.TripId, request.NewMatchingRound, 0)).Kind);
        Assert.Equal(reservation, Assert.Single((await Workflow(trip).InspectAsync(old.TripId, request.NewMatchingRound))!.Attempts).ReservationId);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(message.MessageId, (await db.MatchingInputs.SingleAsync(i => i.TripId == old.TripId)).MessageId);
        Assert.Equal(1, await db.MatchingReceipts.CountAsync(i => i.TripId == old.TripId));
        Assert.Empty(authority.Reserves);
    }

    [Fact]
    public async Task SimulatedTrip_LateOldUnknownReconciliationRetainsOldRound_AndNeverStartsReplacement()
    {
        var old = await ReservedAsync();
        var claims = new MatchingAttemptClaimService(fixture.MatchingOptions, TimeProvider.System);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await claims.TryClaimAsync(old.TripId, old.MatchingRound, old.Ordinal));
        Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(await claims.MarkUnknownAsync(old.TripId, old.MatchingRound, old.Ordinal, old.ReservationId));
        var authority = Authority();
        var trip = new SimulatedTripAuthority();
        // Current permission is denied; old uncertainty still has to be queried.
        Assert.Equal(AttemptExecutionKind.Reserved, (await Execution(trip, authority).ReconcileAsync(old.TripId, old.MatchingRound, old.Ordinal)).Kind);
        Assert.Empty(authority.Reserves);
        Assert.Single(authority.Queries);
        Assert.IsType<ReleaseDriverOutcome.Released>(await Release().ReleaseAsync(ReleaseRequest(old)));
        var request = Request(old);
        var proof = Assert.IsType<ExactReleaseObservation>(await new RescueCleanupObserver(authority).ObserveAsync(old));
        trip.Grant = new(request, proof);
        Assert.True((await Intake(trip, authority).AcceptReplacementAsync(Envelope(request), request)).AckEligible);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal("RESERVED", (await db.MatchingAttempts.SingleAsync(a => a.TripId == old.TripId && a.MatchingRound == old.MatchingRound)).Status);
        Assert.False(await db.MatchingAttempts.AnyAsync(a => a.TripId == old.TripId && a.MatchingRound == request.NewMatchingRound));
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await Execution(trip, authority).StartAsync(old.TripId, old.MatchingRound, old.Ordinal)).Kind);
        Assert.Empty(authority.Reserves);
    }

    private async Task AssertNoReplacementAsync(ClaimedAttempt old)
    {
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.False(await db.MatchingRounds.AnyAsync(r => r.TripId == old.TripId && r.MatchingRound > old.MatchingRound));
        Assert.False(await db.MatchingInputs.AnyAsync(r => r.TripId == old.TripId));
        Assert.False(await db.MatchingReceipts.AnyAsync(r => r.TripId == old.TripId));
    }

    private sealed class SimulatedTripAuthority : ITripReplacementAuthority, ICandidateStartGate, ITripLifecycleAuthority
    {
        public ReplacementRoundPermission? Grant { get; set; }
        public bool AllowLifecycle { get; init; }
        public string? CurrentDriver { get; set; }
        public Guid? CurrentReservation { get; set; }
        public bool SynchronizePermissions { get; init; }
        private int arrived;
        private readonly TaskCompletionSource both = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public async Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct)
        {
            if (SynchronizePermissions)
            {
                if (Interlocked.Increment(ref arrived) == 2) both.TrySetResult();
                await both.Task.WaitAsync(TimeSpan.FromSeconds(10), ct);
            }
            return Grant?.Request == request
                ? ReplacementAuthorityCheck.Grant(Grant)
                : ReplacementAuthorityCheck.Denied;
        }
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct)
        {
            ct.ThrowIfCancellationRequested();
            return Task.FromResult(Grant?.Request is { } r && r.SupersededAttempt.TripId == tripId && r.NewMatchingRound == matchingRound
                ? CandidateStartVerdict.Permitted : CandidateStartVerdict.NotPermitted);
        }
        public Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation, DriverTripLifecycleRequest command, CancellationToken ct)
        {
            ct.ThrowIfCancellationRequested();
            var current = Grant?.Request is { } request && request.SupersededAttempt.TripId == command.TripId &&
                request.NewMatchingRound == command.MatchingRound && CurrentDriver == command.DriverId &&
                CurrentReservation == command.ReservationId;
            return Task.FromResult(new TripLifecycleEvidence(AllowLifecycle || current ? TripLifecyclePermission.Granted : TripLifecyclePermission.Denied, operation, command));
        }
    }

    private sealed class ReleaseCommitLoss(int skip = 0) : DbTransactionInterceptor
    {
        private int commits;
        public override Task TransactionCommittedAsync(DbTransaction transaction, TransactionEndEventData eventData,
            CancellationToken cancellationToken = default) => Interlocked.Increment(ref commits) <= skip ? Task.CompletedTask : Task.FromException(new PostgresException(
                "test-only committed response lost", "FATAL", "FATAL", PostgresErrorCodes.ConnectionFailure));
    }
    private sealed class ReleaseBeforeCommit(bool rollback) : DbTransactionInterceptor
    {
        internal TaskCompletionSource Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<InterceptionResult> TransactionCommittingAsync(DbTransaction transaction,
            TransactionEventData eventData, InterceptionResult result, CancellationToken cancellationToken = default)
        {
            Entered.TrySetResult();
            await Resume.Task.WaitAsync(TimeSpan.FromSeconds(15), cancellationToken);
            if (rollback) throw new PostgresException("test-only precommit failure", "FATAL", "FATAL", PostgresErrorCodes.ConnectionFailure);
            return result;
        }
    }
}
