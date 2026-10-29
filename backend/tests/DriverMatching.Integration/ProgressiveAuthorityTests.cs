extern alias DriverSvc;
extern alias MatchingSvc;

using System.Globalization;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using StackExchange.Redis;
using Npgsql;

namespace DriverMatching.Integration;

// Local application boundary: real Redis discovery, separate Matching/Driver
// PostgreSQL databases and actual Driver services. No authenticated HTTP claim.
[Collection(ReservationReconciliationCollection.Name)]
public sealed class ProgressiveAuthorityTests(ReservationReconciliationFixture fixture, SharedRedisHost redis)
    : IClassFixture<SharedRedisHost>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;
    private static ProgressiveMatchingPolicy Policy => new("authority-test-v1",
        MatchingPolicy.Default with { RadiusMeters = 500, CandidateBudget = 1 },
        MatchingPolicy.Default with { RadiusMeters = 1500, CandidateBudget = 2 },
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 3 });
    private readonly TestCandidateStartGate gate = new();
    private ProgressiveMatchingService Workflow(ICandidateDiscoverySource? discovery = null) => new(fixture.MatchingOptions,
        discovery ?? new CandidateDiscoveryAdapter(redis.Mux), gate, TimeProvider.System);
    private MatchingAttemptClaimService Claims => new(fixture.MatchingOptions, TimeProvider.System);
    private MatchingReservationExecutionService Execution(IDriverReservationAuthority authority) =>
        new(fixture.MatchingOptions, Claims, authority, gate, TimeProvider.System);
    private static TaskCompletionSource Signal() => new(TaskCreationOptions.RunContinuationsAsynchronously);
    private async Task<Guid> AcceptedAsync(ProgressiveMatchingPolicy? policy = null)
    {
        await redis.FlushAsync();
        var trip = Guid.NewGuid();
        var envelope = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1, DateTimeOffset.UtcNow,
            "authority-test", "trip-create", trip.ToString(), 20, new(trip, 8, Lat, Lon));
        Assert.True((await new RideRequestedIntakeService(fixture.MatchingOptions, policy ?? Policy, TimeProvider.System).AcceptAsync(envelope)).AckEligible);
        return trip;
    }
    private async Task<string> DriverAsync(Guid trip, int suffix, int meters)
    {
        var id = $"progressive-{trip:N}-{suffix}";
        await using var db = new DriverDbContext(fixture.DriverOptions);
        db.Drivers.Add(DriverRecord.Available(id, 7, DateTime.UtcNow));
        await db.SaveChangesAsync();
        await redis.Db.GeoAddAsync(redis.GeoKey, Lon, Lat + meters / 111320.0, id);
        await redis.Db.HashSetAsync(redis.MetaKey(id),
        [new("derivedStatus", "AVAILABLE"), new("aggregateVersion", "7"),
            new("capturedAt", DateTime.UtcNow.AddSeconds(-1).ToString("O", CultureInfo.InvariantCulture))]);
        return id;
    }

    [Fact]
    public async Task S0DefinitiveNegativeOpensDurableS1AndReservesCorrectDriver()
    {
        var trip = await AcceptedAsync();
        var first = await DriverAsync(trip, 0, 100);
        var next = await DriverAsync(trip, 1, 1000);
        Assert.IsType<GoOfflineOutcome.WentOffline>(await new GoOfflineService(fixture.DriverOptions,
            TimeProvider.System, new DeferredDriverReservationProjection()).GoOfflineAsync(new(first, 7)));
        var s0 = (await Workflow().OpenStageAsync(trip, 8, 0)).State!;
        Assert.Equal("S0", s0.ToProgressed()!.Stage);
        Assert.Equal("OPEN", s0.ToProgressed()!.Status);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        Assert.Equal(AttemptExecutionKind.Rejected, (await Execution(authority).StartAsync(trip, 8, 0)).Kind);
        var negative = Assert.IsType<ReservationQueryReply.DefinitivelyRejected>(await authority.QueryRealAsync(
            new(trip, 8, 0, first, s0.Attempts[0].ReservationId, 7)));
        Assert.Equal(7, negative.ExpectedVersion);
        var opened = await Workflow().OpenStageAsync(trip, 8, 1);
        Assert.Equal("OPENED", opened.Kind);
        Assert.Equal(next, opened.State!.Attempts[1].DriverId);
        Assert.Equal(AttemptExecutionKind.Reserved, (await Execution(authority).StartAsync(trip, 8, 1)).Kind);
        var final = (await Workflow().InspectAsync(trip, 8))!;
        Assert.Equal("RESERVED", final.RoundStatus);
        Assert.Equal("RESERVED", final.ToProgressed()!.Status);
        Assert.Equal(1, final.StageNo);
        Assert.Equal("FENCED", (await Workflow().OpenStageAsync(trip, 8, 2)).Kind);
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var winner = await driver.Drivers.SingleAsync(d => d.DriverId == next);
        Assert.Equal(final.Attempts[1].ReservationId, winner.ReservationId);
        Assert.Equal(trip, winner.ReservedTripId);
        Assert.Equal(8, winner.Version);
        Assert.False(await driver.ReservationHistory.AnyAsync(h => h.ReservationId == s0.Attempts[0].ReservationId));
        Assert.Equal(1, await driver.ReservationHistory.CountAsync(h => h.TripId == trip));
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var round = await matching.MatchingRounds.SingleAsync(r => r.TripId == trip);
        Assert.Equal(winner.ReservationId, round.WinningReservationId);
        Assert.Equal(next, round.SelectedDriverId);
        Assert.NotNull(round.ResultIdentity);
        Assert.False(await matching.MatchingOutbox.AnyAsync(o => o.TripId == trip && o.MessageType == "MatchingFailed"));
        Assert.Contains(await matching.MatchingOutbox.Where(o => o.TripId == trip).ToListAsync(),
            o => o.MessageType == "MatchingProgressed" && o.EnvelopeJson.Contains("\"RESERVED\"", StringComparison.Ordinal));
    }

    [Fact]
    public async Task ReserveCommitResponseLossBlocksExpansionAndReconcilesAfterCancellation()
    {
        var trip = await AcceptedAsync();
        await DriverAsync(trip, 0, 100);
        await DriverAsync(trip, 1, 1000);
        await Workflow().OpenStageAsync(trip, 8, 0);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        authority.ReserveHook = async (id, ct) =>
        {
            Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(id, ct));
            throw new TimeoutException("test response loss after Driver commit");
        };
        Assert.Equal(AttemptExecutionKind.Unresolved, (await Execution(authority).StartAsync(trip, 8, 0)).Kind);
        var unknown = (await Workflow().InspectAsync(trip, 8))!;
        Assert.Equal("UNKNOWN", unknown.Attempts[0].Status);
        Assert.Equal("UNKNOWN", unknown.ToProgressed()!.Status);
        Assert.Equal("FENCED", (await Workflow().OpenStageAsync(trip, 8, 1)).Kind);
        await Workflow().ObserveCancellationAsync(trip, 8, 21);
        // Durable cancellation also fences claims even if the local test gate is stale.
        Assert.IsType<MatchingAttemptClaimOutcome.InvalidTransition>(await Claims.TryClaimAsync(trip, 8, 0));
        gate.Verdict = CandidateStartVerdict.NotPermitted;
        var reconciled = await Execution(authority).ReconcileAsync(trip, 8, 0, true);
        Assert.Equal(AttemptExecutionKind.Reserved, reconciled.Kind);
        var final = (await Workflow().InspectAsync(trip, 8))!;
        Assert.True(final.CancelRequested);
        Assert.Equal("RESERVED", final.RoundStatus);
        Assert.Equal(unknown.Attempts[0].ReservationId, final.Attempts[0].ReservationId);
        Assert.Single(authority.Reserves);
        Assert.Single(authority.Queries);
        // The late result is retained for Trip-owned exact cleanup, never erased.
    }

    [Fact]
    public async Task DurableCancellationPreventsNotObservedRetryEvenWithStaleLocalGate()
    {
        var trip = await AcceptedAsync();
        await DriverAsync(trip, 0, 100);
        var state = (await Workflow().OpenStageAsync(trip, 8, 0)).State!;
        var attempt = Assert.Single(state.Attempts);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await Claims.TryClaimAsync(trip, 8, 0));
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        await Workflow().ObserveCancellationAsync(trip, 8, 21);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        Assert.Equal(AttemptExecutionKind.Unresolved, (await Execution(authority).ReconcileAsync(trip, 8, 0, true)).Kind);
        Assert.Empty(authority.Reserves);
        Assert.Single(authority.Queries);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.False(await db.ReservationHistory.AnyAsync(h => h.TripId == trip));
        Assert.Equal("UNKNOWN", (await Workflow().InspectAsync(trip, 8))!.Attempts[0].Status);
    }

    [Fact]
    public async Task S2ActiveLateWinnerCannotRaceIntoNoDriver()
    {
        var trip = await AcceptedAsync();
        await Workflow().OpenStageAsync(trip, 8, 0);
        await Workflow().OpenStageAsync(trip, 8, 1);
        await DriverAsync(trip, 0, 2400);
        var s2 = (await Workflow().OpenStageAsync(trip, 8, 2)).State!;
        var committed = Signal();
        var release = Signal();
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        authority.ReserveHook = async (id, ct) =>
        {
            var result = await authority.ReserveRealAsync(id, ct);
            committed.TrySetResult();
            await release.Task.WaitAsync(ct);
            return result;
        };
        var reserve = Execution(authority).StartAsync(trip, 8, 0);
        try
        {
            await committed.Task.WaitAsync(TimeSpan.FromSeconds(4));
            var terminal = await Workflow().CompleteNoDriverAsync(trip, 8, s2.WorkflowVersion);
            Assert.Equal("FENCED", terminal.Kind);
            Assert.Equal("IN_FLIGHT", Assert.Single(terminal.State!.Attempts).Status);
        }
        finally { release.TrySetResult(); }
        Assert.Equal(AttemptExecutionKind.Reserved, (await reserve).Kind);
        Assert.Equal("FENCED", (await Workflow().CompleteNoDriverAsync(trip, 8, s2.WorkflowVersion)).Kind);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal("RESERVED", (await db.MatchingRounds.SingleAsync(x => x.TripId == trip)).Status);
        Assert.False(await db.MatchingOutbox.AnyAsync(x => x.TripId == trip && x.MessageType == "MatchingFailed"));
        Assert.Contains(await db.MatchingOutbox.Where(x => x.TripId == trip).ToListAsync(),
            x => x.MessageType == "MatchingProgressed" && x.EnvelopeJson.Contains("\"RESERVED\"", StringComparison.Ordinal));
    }

    [Fact]
    public async Task StaleDiscoveryResponseCannotOverwriteTerminalNoDriver()
    {
        var trip = await AcceptedAsync();
        await Workflow().OpenStageAsync(trip, 8, 0);
        await DriverAsync(trip, 0, 1000);
        var discovered = Signal();
        var release = Signal();
        var stale = Workflow(new DelayedDiscovery(new CandidateDiscoveryAdapter(redis.Mux), discovered, release))
            .OpenStageAsync(trip, 8, 1);
        MatchingProgress terminal;
        try
        {
            await discovered.Task.WaitAsync(TimeSpan.FromSeconds(10));
            await redis.FlushAsync();
            await Workflow().OpenStageAsync(trip, 8, 1);
            var s2 = (await Workflow().OpenStageAsync(trip, 8, 2)).State!;
            terminal = (await Workflow().CompleteNoDriverAsync(trip, 8, s2.WorkflowVersion)).State!;
        }
        finally { release.TrySetResult(); }
        var replay = await stale;
        Assert.Equal("REPLAY", replay.Kind);
        Assert.Equal("NO_DRIVER", replay.State!.RoundStatus);
        Assert.Equal(terminal.ResultIdentity, replay.State.ResultIdentity);
        Assert.Empty(replay.State.Attempts);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Single(await db.MatchingOutbox.Where(x =>
            x.TripId == trip && x.MessageType == "MatchingFailed").ToListAsync());
    }

    private sealed class DelayedDiscovery(ICandidateDiscoverySource source, TaskCompletionSource discovered, TaskCompletionSource release) : ICandidateDiscoverySource
    {
        public async Task<DiscoveryOutcome> DiscoverAsync(double a, double b, MatchingPolicy p, DateTime time, CancellationToken ct = default)
        {
            var result = await source.DiscoverAsync(a, b, p, time, ct);
            discovered.TrySetResult();
            await release.Task.WaitAsync(ct);
            return result;
        }
    }

    [Fact]
    public async Task CancellationCommittedDuringPermissionMustFenceNotObservedRetry()
    {
        var trip = await AcceptedAsync(Policy with { S0 = Policy.S0 with { CandidateBudget = 2 } });
        var driverId = await DriverAsync(trip, 0, 100);
        await DriverAsync(trip, 1, 200);
        var state = (await Workflow().OpenStageAsync(trip, 8, 0)).State!;
        var attempt = state.Attempts[0];
        await Claims.TryClaimAsync(trip, 8, 0);
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        authority.QueryHook = async (id, ct) =>
        {
            var reply = await authority.QueryRealAsync(id, ct);
            Assert.IsType<ReservationQueryReply.NotObserved>(reply);
            return reply;
        };
        var permission = new AwaitedPermission();
        var pending = new MatchingReservationExecutionService(fixture.MatchingOptions, Claims, authority,
            permission, TimeProvider.System).ReconcileAsync(trip, 8, 0, true);
        try
        {
            await permission.Entered.Task.WaitAsync(TimeSpan.FromSeconds(4));
            await Workflow().ObserveCancellationAsync(trip, 8, 21);
            await using var matching = new MatchingDbContext(fixture.MatchingOptions);
            await using var connection = new NpgsqlConnection(matching.Database.GetConnectionString());
            await connection.OpenAsync();
            await using var command = new NpgsqlCommand("SELECT cancel_requested AND cancellation_source_version = 21 FROM matching_rounds WHERE trip_id = $1 AND matching_round = 8", connection);
            command.Parameters.AddWithValue(trip);
            Assert.Equal(true, await command.ExecuteScalarAsync());
        }
        finally { permission.Release.TrySetResult(); }
        var result = await pending;
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var effects = await driver.ReservationHistory.CountAsync(h => h.TripId == trip);
        Assert.True(authority.Reserves.Count == 0 && effects == 0,
            $"Durable cancellation committed before permission returned; ReserveCalls={authority.Reserves.Count}; DriverHistory={effects}; Result={result.Kind}");
        var owner = await driver.Drivers.SingleAsync(d => d.DriverId == driverId);
        Assert.Equal("AVAILABLE", owner.Status);
        Assert.Null(owner.ReservationId);
        Assert.Equal(7, owner.Version);
        var final = (await Workflow().InspectAsync(trip, 8))!;
        Assert.True(final.CancelRequested);
        Assert.Equal(0, final.StageNo);
        Assert.Single(final.Stages);
        Assert.Equal("UNKNOWN", final.Attempts[0].Status);
        Assert.Equal(attempt.ReservationId, final.Attempts[0].ReservationId);
        Assert.Equal("READY", final.Attempts[1].Status);
        await Execution(authority).ReconcileAsync(trip, 8, 0, true);
        Assert.Equal(2, authority.Queries.Count);
        Assert.All(authority.Queries, id => Assert.Equal(attempt.ReservationId, id.ReservationId));
        Assert.Empty(authority.Reserves);
    }

    private sealed class AwaitedPermission : ICandidateStartGate
    {
        internal TaskCompletionSource Entered { get; } = Signal();
        internal TaskCompletionSource Release { get; } = Signal();
        public async Task<CandidateStartVerdict> CheckAsync(Guid tripId, int round, CancellationToken ct)
        {
            Entered.TrySetResult();
            await Release.Task.WaitAsync(ct);
            return CandidateStartVerdict.Permitted;
        }
    }

    [Theory]
    [InlineData("denied")]
    [InlineData("unknown")]
    [InlineData("unavailable")]
    public async Task RetryWithoutConfirmedPermissionPreservesUnknownAndDriverState(string permission)
    {
        var trip = await AcceptedAsync();
        var driverId = await DriverAsync(trip, 0, 100);
        var attempt = (await Workflow().OpenStageAsync(trip, 8, 0)).State!.Attempts[0];
        await Claims.TryClaimAsync(trip, 8, 0);
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        var result = await new MatchingReservationExecutionService(fixture.MatchingOptions, Claims, authority,
            new UnconfirmedPermission(permission), TimeProvider.System).ReconcileAsync(trip, 8, 0, true);
        Assert.Equal(permission == "unavailable" ? AttemptExecutionKind.DependencyUnavailable : AttemptExecutionKind.Unresolved, result.Kind);
        Assert.Empty(authority.Reserves);
        Assert.Single(authority.Queries);
        var state = (await Workflow().InspectAsync(trip, 8))!;
        Assert.False(state.CancelRequested);
        Assert.Equal("UNKNOWN", state.Attempts[0].Status);
        Assert.Equal(attempt.ReservationId, state.Attempts[0].ReservationId);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.False(await db.ReservationHistory.AnyAsync(h => h.TripId == trip));
        Assert.Null((await db.Drivers.SingleAsync(d => d.DriverId == driverId)).ReservationId);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task CompetingDecisionWhilePermissionAwaitsCannotAuthorizeStaleRetry(bool winner)
    {
        var trip = await AcceptedAsync();
        var driverId = await DriverAsync(trip, 0, 100);
        var attempt = (await Workflow().OpenStageAsync(trip, 8, 0)).State!.Attempts[0];
        var identity = new ClaimedAttempt(trip, 8, 0, driverId, attempt.ReservationId, 7);
        await Claims.TryClaimAsync(trip, 8, 0);
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        var permission = new AwaitedPermission();
        var pending = new MatchingReservationExecutionService(fixture.MatchingOptions, Claims, authority,
            permission, TimeProvider.System).ReconcileAsync(trip, 8, 0, true);
        try
        {
            await permission.Entered.Task.WaitAsync(TimeSpan.FromSeconds(4));
            if (!winner)
                Assert.IsType<GoOfflineOutcome.WentOffline>(await new GoOfflineService(fixture.DriverOptions,
                    TimeProvider.System, new DeferredDriverReservationProjection()).GoOfflineAsync(new(driverId, 7)));
            var decision = await authority.ReserveRealAsync(identity);
            if (winner) Assert.IsType<ReservationReserveReply.Reserved>(decision);
            else Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(decision);
            Assert.Equal(winner ? AttemptExecutionKind.Reserved : AttemptExecutionKind.Rejected,
                (await Execution(authority).ReconcileAsync(trip, 8, 0)).Kind);
            if (!winner) Assert.Equal("OPENED", (await Workflow().OpenStageAsync(trip, 8, 1)).Kind);
        }
        finally { permission.Release.TrySetResult(); }
        Assert.Equal(AttemptExecutionKind.StaleObservation, (await pending).Kind);
        Assert.Empty(authority.Reserves);
        var state = (await Workflow().InspectAsync(trip, 8))!;
        Assert.Equal(winner ? "RESERVED" : "REJECTED", state.Attempts[0].Status);
        Assert.Equal(attempt.ReservationId, state.Attempts[0].ReservationId);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.Equal(winner ? 1 : 0, await db.ReservationHistory.CountAsync(h => h.TripId == trip));
    }

    [Fact]
    public async Task UncancelledPermissionAllowsBoundedExactRetry()
    {
        var trip = await AcceptedAsync();
        var driverId = await DriverAsync(trip, 0, 100);
        var attempt = (await Workflow().OpenStageAsync(trip, 8, 0)).State!.Attempts[0];
        await Claims.TryClaimAsync(trip, 8, 0);
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        Assert.Equal(AttemptExecutionKind.Reserved, (await Execution(authority).ReconcileAsync(trip, 8, 0, true)).Kind);
        Assert.Equal(new ClaimedAttempt(trip, 8, 0, driverId, attempt.ReservationId, 7), Assert.Single(authority.Reserves));
        Assert.Single(authority.Queries);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.Equal(attempt.ReservationId, (await db.ReservationHistory.SingleAsync(h => h.TripId == trip)).ReservationId);
        Assert.Equal(attempt.ReservationId, (await db.Drivers.SingleAsync(d => d.DriverId == driverId)).ReservationId);
        Assert.Equal("RESERVED", (await Workflow().InspectAsync(trip, 8))!.RoundStatus);
    }

    [Fact]
    public async Task CancellationAfterFinalRetryAdmissionRetainsLateWinnerForExactCleanup()
    {
        var trip = await AcceptedAsync();
        await DriverAsync(trip, 0, 100);
        var attempt = (await Workflow().OpenStageAsync(trip, 8, 0)).State!.Attempts[0];
        await Claims.TryClaimAsync(trip, 8, 0);
        await Claims.MarkUnknownAsync(trip, 8, 0, attempt.ReservationId);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        authority.ReserveHook = async (id, ct) =>
        {
            // This callback begins only after final admission. Cancellation
            // commits here, proving no Matching row lock crosses Driver I/O.
            Assert.Equal("CANCELLATION_OBSERVED", (await Workflow().ObserveCancellationAsync(trip, 8, 21, ct)).Kind);
            return await authority.ReserveRealAsync(id, ct);
        };
        Assert.Equal(AttemptExecutionKind.Reserved, (await Execution(authority).ReconcileAsync(trip, 8, 0, true)).Kind);
        var sent = Assert.Single(authority.Reserves);
        Assert.Equal(attempt.ReservationId, sent.ReservationId);
        Assert.Equal(7, sent.ObservedDriverVersion);
        var state = (await Workflow().InspectAsync(trip, 8))!;
        Assert.True(state.CancelRequested);
        Assert.Equal("RESERVED", state.RoundStatus);
        Assert.Equal(attempt.ReservationId, state.Attempts[0].ReservationId);
        Assert.Equal("FENCED", (await Workflow().OpenStageAsync(trip, 8, 1)).Kind);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.Equal(attempt.ReservationId, (await db.ReservationHistory.SingleAsync(h => h.TripId == trip)).ReservationId);
    }

    private sealed class UnconfirmedPermission(string outcome) : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int round, CancellationToken ct) => outcome switch
        {
            "denied" => Task.FromResult(CandidateStartVerdict.NotPermitted),
            "unknown" => Task.FromResult(CandidateStartVerdict.Unknown),
            _ => throw new HttpRequestException("test permission dependency unavailable")
        };
    }
}
