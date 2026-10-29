using System.Data.Common;
using System.Globalization;
using System.Net;
using System.Text.Json;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Npgsql;
using RideHailing.Messaging;
using StackExchange.Redis;

namespace Matching.Tests;

// PostgreSQL is the durable oracle; every discovery/concurrency proof uses Redis.
// Direct REJECTED writes below are explicitly local workflow preconditions.
// Real Driver authority proofs live in DriverMatching.Integration.
[Collection(MatchingPostgresCollection.Name)]
public sealed class ProgressiveMatchingTests(MatchingPostgresFixture pg, MatchingRedisFixture redis)
    : IClassFixture<MatchingRedisFixture>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);
    private DbContextOptions<MatchingDbContext> Options(IInterceptor? interceptor = null)
    {
        var builder = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(pg.ConnectionString);
        if (interceptor is not null) builder.AddInterceptors(interceptor);
        return builder.Options;
    }
    private static ProgressiveMatchingPolicy Policy => new("test-progressive-v1",
        MatchingPolicy.Default with { RadiusMeters = 500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 1500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 1, MaxDiscoveryScan = 20 });
    private static MessageEnvelopeV1<RideRequested> Message(Guid? trip = null) => CreateMessage(trip ?? Guid.NewGuid());
    private static MessageEnvelopeV1<RideRequested> CreateMessage(Guid trip) => new(Guid.NewGuid(), "RideRequested", 1,
        Slice2Builders.T0, "test-correlation", "source-command", trip.ToString("D"), 12, new(trip, 4, Lat, Lon));
    private RideRequestedIntakeService Intake(IInterceptor? interceptor = null, ProgressiveMatchingPolicy? policy = null) =>
        new(Options(interceptor), policy ?? Policy, clock);
    private ProgressiveMatchingService Service(ICandidateDiscoverySource? source = null, ICandidateStartGate? gate = null,
        IInterceptor? interceptor = null) => new(Options(interceptor), source ?? new CandidateDiscoveryAdapter(redis.Mux), gate ?? new Permit(), clock);
    private async Task<Guid> AcceptedAsync()
    {
        await redis.FlushAsync();
        var message = Message();
        Assert.True((await Intake().AcceptAsync(message)).AckEligible);
        return message.Payload.TripId;
    }
    private async Task SeedAsync(string driver, double northMeters)
    {
        await redis.Db.GeoAddAsync(CandidateDiscoveryAdapter.CandidatesGeoKey, Lon, Lat + northMeters / 111320, driver);
        await redis.Db.HashSetAsync(CandidateDiscoveryAdapter.MetaKey(driver),
        [new("derivedStatus", "AVAILABLE"), new("aggregateVersion", "7"),
            new("capturedAt", Slice2Builders.T0.UtcDateTime.AddSeconds(-10).ToString("O", CultureInfo.InvariantCulture))]);
    }
    private async Task RejectFixtureAsync(Guid trip, int ordinal)
    {
        // Establish conclusive local state, without claiming this is Driver evidence.
        await using var db = new MatchingDbContext(Options());
        Assert.Equal(1, await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE matching_attempts SET status = 'REJECTED' WHERE trip_id = {trip} AND matching_round = 4 AND ordinal = {ordinal} AND status = 'READY'"));
    }
    private static TaskCompletionSource Signal() => new(TaskCreationOptions.RunContinuationsAsynchronously);

    [Theory]
    [InlineData(0)] [InlineData(1)] [InlineData(2)] [InlineData(3)] [InlineData(4)] [InlineData(5)]
    public void PolicyRejectsMalformedOrContradictoryStages(int defect)
    {
        var invalid = defect switch
        {
            0 => Policy with { S1 = Policy.S1 with { RadiusMeters = Policy.S0.RadiusMeters } },
            1 => Policy with { S0 = Policy.S0 with { CandidateBudget = 0 } },
            2 => Policy with { S2 = Policy.S2 with { MaxDiscoveryScan = 0 } },
            3 => Policy with { S1 = Policy.S1 with { RankingConfigVersion = "client-v2" } },
            4 => Policy with { S1 = Policy.S1 with { RequiredCapability = "other" } },
            _ => Policy with { S2 = Policy.S2 with { FreshnessThreshold = TimeSpan.FromSeconds(1) } }
        };
        Assert.Throws<InvalidOperationException>(invalid.ThrowIfInvalid);
        Policy.ThrowIfInvalid();
    }

    [Fact]
    public async Task ExhaustedStagesAppendDenseGlobalOrdinalsAndExcludePriorDriverBeforeBudget()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("near", 100);
        await SeedAsync("middle", 1000);
        await SeedAsync("far", 2400);
        var service = Service();
        var s0 = (await service.OpenStageAsync(trip, 4, 0)).State!;
        Assert.Equal("near", Assert.Single(s0.Attempts).DriverId);
        Assert.Equal("FENCED", (await service.OpenStageAsync(trip, 4, 1)).Kind); // READY is not exhausted.
        await RejectFixtureAsync(trip, 0);
        var s1 = (await service.OpenStageAsync(trip, 4, 1)).State!;
        Assert.Equal(new[] { "near", "middle" }, s1.Attempts.Select(a => a.DriverId));
        await RejectFixtureAsync(trip, 1);
        var s2 = (await service.OpenStageAsync(trip, 4, 2)).State!;
        Assert.Equal(new[] { 0, 1, 2 }, s2.Attempts.Select(a => a.Ordinal));
        Assert.Equal(new[] { 0, 1, 2 }, s2.Attempts.Select(a => a.StageNo));
        Assert.Equal(new[] { "near", "middle", "far" }, s2.Attempts.Select(a => a.DriverId));
        Assert.Equal(s0.Attempts[0].ReservationId, s2.Attempts[0].ReservationId);
        Assert.Equal(new[] { "EXHAUSTED", "EXHAUSTED", "OPEN" }, s2.Stages.Select(s => s.Status));
        // The older replay surface accepts stage intervals without weakening legacy validation.
        var replay = await new MatchingRoundService(Options(), new CandidateDiscoveryAdapter(redis.Mux), MatchingPolicy.Default, clock)
            .GetOrCreateAsync(trip, 4, Lat, Lon);
        Assert.Equal(3, Assert.IsType<MatchingRoundOutcome.CanonicalRound>(replay).Attempts.Count);
    }

    [Theory]
    [InlineData(0, false)] [InlineData(0, true)] [InlineData(1, false)] [InlineData(1, true)]
    public async Task ActiveOrUnknownBlocksSuccessorStageAndAnySecondCandidate(int stage, bool unknown)
    {
        var trip = await AcceptedAsync();
        var service = Service();
        if (stage == 1) await service.OpenStageAsync(trip, 4, 0); // Complete empty Redis scan.
        await SeedAsync("uncertain", stage == 0 ? 100 : 1000);
        var current = (await service.OpenStageAsync(trip, 4, stage)).State!;
        var attempt = Assert.Single(current.Attempts);
        var claims = new MatchingAttemptClaimService(Options(), clock);
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await claims.TryClaimAsync(trip, 4, 0));
        if (unknown) Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(await claims.MarkUnknownAsync(trip, 4, 0, attempt.ReservationId));
        await SeedAsync("next", 2400);
        var blocked = await service.OpenStageAsync(trip, 4, stage + 1);
        Assert.Equal("FENCED", blocked.Kind);
        Assert.Equal(stage, blocked.State!.StageNo);
        Assert.Equal("UNKNOWN", blocked.State.Progress);
        Assert.Single(blocked.State.Attempts);
        Assert.Equal(unknown ? "UNKNOWN" : "IN_FLIGHT", blocked.State.Attempts[0].Status);
    }

    [Fact]
    public async Task SubMicrosecondClockFreezesSameInstantInSnapshotAndPostgres()
    {
        var trip = await AcceptedAsync();
        clock.Advance(TimeSpan.FromTicks(7));
        var state = (await Service().OpenStageAsync(trip, 4, 0)).State!;
        var stage = Assert.Single(state.Stages);
        var snapshot = JsonSerializer.Deserialize<MatchingRoundSnapshot>(stage.SnapshotJson)!;
        Assert.Equal(stage.EvaluatedAt, snapshot.EvaluatedAtUtc);
        Assert.Equal(0, snapshot.EvaluatedAtUtc.Ticks % 10);
        Assert.Equal("REPLAY", (await Service().OpenStageAsync(trip, 4, 0)).Kind);
    }

    [Fact]
    public async Task SameStageReplaySurvivesRedisClockAndPolicyChangesAndRestart()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("original", 100);
        var before = (await Service().OpenStageAsync(trip, 4, 0)).State!;
        await redis.FlushAsync();
        await SeedAsync("replacement", 1);
        clock.Advance(TimeSpan.FromDays(5));
        // Changing server defaults cannot replace the accepted bundle.
        var m = CreateMessage(trip);
        Assert.Equal(IntakeKind.Replay, (await Intake(policy: ProgressiveMatchingPolicy.Default).AcceptAsync(m)).Kind);
        var replay = await Service(new RejectDiscovery()).OpenStageAsync(trip, 4, 0);
        Assert.Equal("REPLAY", replay.Kind);
        Assert.Equal(before.Stages[0].SnapshotJson, replay.State!.Stages[0].SnapshotJson);
        Assert.Equal(before.Stages[0].PolicyJson, replay.State.Stages[0].PolicyJson);
        Assert.Equal(before.Attempts[0].ReservationId, replay.State.Attempts[0].ReservationId);
        Assert.Equal(before.WorkflowVersion, replay.State.WorkflowVersion);
    }

    [Theory]
    [InlineData(0)] [InlineData(1)]
    public async Task TwoStageWorkersConvergeToSingleCanonicalSnapshot(int stage)
    {
        var trip = await AcceptedAsync();
        if (stage == 1) await Service().OpenStageAsync(trip, 4, 0);
        await SeedAsync("race", 100);
        var both = Signal();
        int calls = 0;
        var discovery = new WrappedDiscovery(new CandidateDiscoveryAdapter(redis.Mux), async () =>
        {
            if (Interlocked.Increment(ref calls) == 2) both.TrySetResult();
            await both.Task.WaitAsync(TimeSpan.FromSeconds(20));
        });
        var results = await Task.WhenAll(Service(discovery).OpenStageAsync(trip, 4, stage), Service(discovery).OpenStageAsync(trip, 4, stage));
        Assert.Single(results, r => r.Kind == "OPENED");
        Assert.Single(results, r => r.Kind == "REPLAY");
        Assert.Equal(results[0].State!.Attempts[0].ReservationId, results[1].State!.Attempts[0].ReservationId);
        var durable = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal(stage + 1, durable.Stages.Count);
        Assert.Single(durable.Attempts);
    }

    [Fact]
    public async Task StageCommitResponseLossRecoversExactSnapshotWithoutRedis()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("commit-loss", 100);
        await Assert.ThrowsAsync<NpgsqlException>(() => Service(interceptor: new LostStageWriteCommit()).OpenStageAsync(trip, 4, 0));
        var before = (await Service().InspectAsync(trip, 4))!;
        var replay = await Service(new RejectDiscovery()).OpenStageAsync(trip, 4, 0);
        Assert.Equal("REPLAY", replay.Kind);
        Assert.Equal(before.Attempts[0].ReservationId, replay.State!.Attempts[0].ReservationId);
        Assert.Equal(before.Stages[0].SnapshotJson, replay.State.Stages[0].SnapshotJson);
        Assert.Contains(await Service().ListRecoverableAsync(100), key => key.TripId == trip && key.CurrentStage == 0);
    }

    [Fact]
    public async Task IncompleteRealRedisScanCannotCreateEmptyStage()
    {
        await redis.FlushAsync();
        var m = Message();
        var p = Policy with { S0 = Policy.S0 with { MaxDiscoveryScan = 1 } };
        Assert.True((await Intake(policy: p).AcceptAsync(m)).AckEligible);
        await SeedAsync("scan1", 100);
        await SeedAsync("scan2", 200);
        var result = await Service().OpenStageAsync(m.Payload.TripId, 4, 0);
        Assert.Equal("DISCOVERY_INCOMPLETE", result.Kind);
        Assert.Equal(-1, result.State!.StageNo);
        Assert.Empty(result.State.Stages);
        Assert.Empty(result.State.Attempts);
    }

    [Fact]
    public async Task RedisConnectionLossDoesNotMeanZeroCandidates()
    {
        var trip = await AcceptedAsync();
        using var unavailable = await ConnectionMultiplexer.ConnectAsync("127.0.0.1:1,abortConnect=false,connectTimeout=100,syncTimeout=100,asyncTimeout=100,connectRetry=0");
        var result = await Service(new CandidateDiscoveryAdapter(unavailable)).OpenStageAsync(trip, 4, 0);
        Assert.Equal("DISCOVERY_UNAVAILABLE", result.Kind);
        Assert.Empty((await Service().InspectAsync(trip, 4))!.Stages);
    }

    [Fact]
    public async Task IntakeDeduplicatesBothMessageAndLogicalInputAndRejectsContradictions()
    {
        var m = Message();
        Assert.Equal(IntakeKind.Accepted, (await Intake().AcceptAsync(m)).Kind);
        Assert.Equal(IntakeKind.Replay, (await Intake().AcceptAsync(m)).Kind);
        Assert.Equal(IntakeKind.Replay, (await Intake().AcceptAsync(m with { MessageId = Guid.NewGuid() })).Kind);
        Assert.Equal(IntakeKind.Conflict, (await Intake().AcceptAsync(m with { Payload = m.Payload with { PickupLatitude = 12 } })).Kind);
        Assert.Equal(IntakeKind.Conflict, (await Intake().AcceptAsync(m with { MessageId = Guid.NewGuid(), AggregateVersion = 13 })).Kind);
        Assert.Equal(IntakeKind.Invalid, (await Intake().AcceptAsync(m with { AggregateId = Guid.NewGuid().ToString() })).Kind);
        await using var db = new MatchingDbContext(Options());
        var input = await db.MatchingInputs.SingleAsync(x => x.TripId == m.Payload.TripId);
        Assert.Equal(12, input.SourceVersion);
        Assert.Equal(m.MessageId, input.MessageId);
        Assert.Equal(2, await db.MatchingReceipts.CountAsync(x => x.TripId == m.Payload.TripId));
        Assert.Equal(Policy, JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(input.PolicyJson));
    }

    [Theory]
    [InlineData(true)] [InlineData(false)]
    public async Task ConcurrentIntakeDuplicatesConvergeAfterReceiptAndRoundArbitration(bool sameMessage)
    {
        var m = Message();
        var barrier = new SaveBarrier();
        var other = sameMessage ? m : m with { MessageId = Guid.NewGuid() };
        var results = await Task.WhenAll(Intake(barrier).AcceptAsync(m), Intake(barrier).AcceptAsync(other));
        Assert.All(results, r => Assert.True(r.AckEligible));
        Assert.Single(results, r => r.Kind == IntakeKind.Accepted);
        await using var db = new MatchingDbContext(Options());
        Assert.Single(await db.MatchingReceipts.Where(x => x.MessageId == m.MessageId).ToListAsync());
        Assert.Single(await db.MatchingInputs.Where(x => x.TripId == m.Payload.TripId).ToListAsync());
        Assert.Equal(sameMessage ? 1 : 2, await db.MatchingReceipts.CountAsync(x => x.TripId == m.Payload.TripId));
    }

    [Fact]
    public async Task LogicalInputCommittedBetweenLookupsIsReplayRatherThanLegacyConflict()
    {
        var message = Message();
        var other = message with { MessageId = Guid.NewGuid() };
        var faultpoint = new BeforeRoundLookup(async () => Assert.Equal(IntakeKind.Accepted, (await Intake().AcceptAsync(other)).Kind));
        Assert.Equal(IntakeKind.Replay, (await Intake(faultpoint).AcceptAsync(message)).Kind);
        await using var db = new MatchingDbContext(Options());
        Assert.Equal(2, await db.MatchingReceipts.CountAsync(x => x.TripId == message.Payload.TripId));
        Assert.Single(await db.MatchingInputs.Where(x => x.TripId == message.Payload.TripId).ToListAsync());
    }

    [Theory]
    [InlineData("logical-input")]
    [InlineData("message-business")]
    [InlineData("message-lineage")]
    [InlineData("message-aggregate")]
    public async Task ConcurrentContradictoryIntakePreservesOnlyWinningInputAndReceipt(string conflict)
    {
        var first = Message();
        var secondTrip = conflict == "message-aggregate" ? Guid.NewGuid() : first.Payload.TripId;
        var second = first with
        {
            MessageId = conflict == "logical-input" ? Guid.NewGuid() : first.MessageId,
            AggregateId = secondTrip.ToString("D"),
            AggregateVersion = conflict == "message-lineage" ? first.AggregateVersion : 13,
            CorrelationId = "other-correlation", CausationId = "other-causation",
            OccurredAt = first.OccurredAt.AddSeconds(1),
            Payload = first.Payload with { TripId = secondTrip,
                PickupLatitude = conflict == "message-lineage" ? first.Payload.PickupLatitude : Lat + 0.01 }
        };
        var alternatePolicy = Policy with { Version = "alternate-server-bundle", S0 = Policy.S0 with { RadiusMeters = 400 } };
        var connectionIds = new System.Collections.Concurrent.ConcurrentDictionary<int, byte>();
        IInterceptor barrier = conflict == "logical-input" ? new InputProposalBarrier(connectionIds) : new ReceiptInsertBarrier(connectionIds);
        var results = await Task.WhenAll(Intake(barrier).AcceptAsync(first), Intake(barrier, alternatePolicy).AcceptAsync(second));
        Assert.Single(results, x => x.Kind == IntakeKind.Accepted);
        Assert.Single(results, x => x.Kind == IntakeKind.Conflict);
        Assert.Equal(2, connectionIds.Count);
        var wonFirst = results[0].Kind == IntakeKind.Accepted;
        var winner = wonFirst ? first : second;
        var loser = wonFirst ? second : first;
        var trips = new[] { first.Payload.TripId, second.Payload.TripId };
        await using var db = new MatchingDbContext(Options());
        var input = Assert.Single(await db.MatchingInputs.AsNoTracking().Where(x => trips.Contains(x.TripId)).ToListAsync());
        Assert.Equal(winner.Payload.TripId, input.TripId);
        Assert.Equal(winner.Payload.PickupLatitude, input.PickupLatitude);
        Assert.Equal(winner.Payload.PickupLongitude, input.PickupLongitude);
        Assert.Equal(winner.AggregateVersion, input.SourceVersion);
        Assert.Equal(winner.MessageId, input.MessageId);
        Assert.Equal(winner.CorrelationId, input.CorrelationId);
        Assert.Equal(winner.CausationId, input.CausationId);
        Assert.Equal(wonFirst ? Policy : alternatePolicy, JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(input.PolicyJson));
        Assert.Single(await db.MatchingRounds.Where(x => trips.Contains(x.TripId)).ToListAsync());
        var receipt = Assert.Single(await db.MatchingReceipts.Where(x => trips.Contains(x.TripId)).ToListAsync());
        Assert.Equal(input.TripId, receipt.TripId);
        Assert.Equal(input.MatchingRound, receipt.MatchingRound);
        Assert.Equal(winner.MessageId, receipt.MessageId);
        Assert.Equal("ACCEPTED", (await Service().InspectAsync(input.TripId, input.MatchingRound))!.Progress);
        Assert.Equal(IntakeKind.Replay, (await Intake().AcceptAsync(winner)).Kind);
        Assert.Equal(IntakeKind.Conflict, (await Intake().AcceptAsync(loser)).Kind);
        await using var restarted = new MatchingDbContext(Options());
        var unchanged = await restarted.MatchingInputs.SingleAsync(x => x.TripId == input.TripId && x.MatchingRound == input.MatchingRound);
        Assert.Equal(input.BusinessFingerprint, unchanged.BusinessFingerprint);
        Assert.Equal(input.PolicyJson, unchanged.PolicyJson);
        Assert.Equal(input.SourceVersion, unchanged.SourceVersion);
        Assert.Single(await restarted.MatchingReceipts.Where(x => trips.Contains(x.TripId)).ToListAsync());
    }

    [Fact]
    public async Task InputReceiptAndRoundRollbackTogetherAfterWrites()
    {
        var m = Message();
        await Assert.ThrowsAsync<InvalidOperationException>(() => Intake(new FailAfterSave()).AcceptAsync(m));
        await using var db = new MatchingDbContext(Options());
        Assert.False(await db.MatchingRounds.AnyAsync(x => x.TripId == m.Payload.TripId));
        Assert.False(await db.MatchingInputs.AnyAsync(x => x.TripId == m.Payload.TripId));
        Assert.False(await db.MatchingReceipts.AnyAsync(x => x.MessageId == m.MessageId));
    }

    [Fact]
    public async Task IntakeCommitResponseLossIsNotAckEligibleAndSameMessageRecovers()
    {
        var m = Message();
        var first = await Intake(new LostCommit()).AcceptAsync(m);
        Assert.Equal(IntakeKind.AcceptanceUnknown, first.Kind);
        Assert.False(first.AckEligible);
        await using var db = new MatchingDbContext(Options());
        Assert.True(await db.MatchingInputs.AnyAsync(x => x.TripId == m.Payload.TripId));
        Assert.True(await db.MatchingReceipts.AnyAsync(x => x.MessageId == m.MessageId));
        Assert.Equal(IntakeKind.Replay, (await Intake().AcceptAsync(m)).Kind);
    }

    [Fact]
    public async Task TerminalTransitionAndOutboxRollbackTogetherThenReplaySameResult()
    {
        var trip = await AcceptedAsync();
        var service = Service();
        for (var n = 0; n < 3; n++) Assert.Equal("OPENED", (await service.OpenStageAsync(trip, 4, n)).Kind);
        var ready = (await service.InspectAsync(trip, 4))!;
        await Assert.ThrowsAsync<InvalidOperationException>(() => Service(interceptor: new FailAfterSave()).CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion));
        await using (var db = new MatchingDbContext(Options()))
        {
            Assert.Equal("PROCESSING", (await db.MatchingRounds.SingleAsync(x => x.TripId == trip)).Status);
            Assert.False(await db.MatchingOutbox.AnyAsync(x =>
                x.TripId == trip && x.MessageType == "MatchingFailed"));
        }
        var done = await service.CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion);
        var replay = await Service().CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion);
        Assert.Equal("NO_DRIVER", done.Kind);
        Assert.Equal("REPLAY", replay.Kind);
        Assert.Equal(done.State!.ResultIdentity, replay.State!.ResultIdentity);
        var terminalStageReplay = await Service(new RejectDiscovery()).OpenStageAsync(trip, 4, 2);
        Assert.Equal("REPLAY", terminalStageReplay.Kind);
        Assert.Equal("NO_DRIVER", terminalStageReplay.State!.RoundStatus);
        await using var persisted = new MatchingDbContext(Options());
        var outgoing = Assert.Single(await persisted.MatchingOutbox
            .Where(x => x.TripId == trip && x.MessageType == "MatchingFailed").ToListAsync());
        Assert.Equal(done.State.ResultIdentity, outgoing.MessageId);
        var envelope = JsonSerializer.Deserialize<MessageEnvelopeV1<MatchingFailed>>(outgoing.EnvelopeJson)!;
        envelope.Validate();
        Assert.Equal(done.State.WorkflowVersion, envelope.AggregateVersion);
        Assert.Equal("MatchingFailed", envelope.MessageType);
        Assert.Equal("EXHAUSTED", done.State.Progress);
    }

    [Fact]
    public async Task TripCancellationTerminalizesAnUnstartedRoundAndLeavesRecoveryScan()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("cancel-ready", 100);
        var opened = (await Service().OpenStageAsync(trip, 4, 0)).State!;
        var attempt = Assert.Single(opened.Attempts);

        var cancelled = await Service().CancelFromTripAsync(trip, 4, 13);
        Assert.Equal("CANCELLED", cancelled.Kind);
        Assert.Equal("CANCELLED", cancelled.State!.RoundStatus);
        Assert.True(cancelled.State.CancelRequested);
        Assert.Equal(attempt.ReservationId,
            Assert.Single((await Service().InspectAsync(trip, 4))!.Attempts).ReservationId);
        Assert.DoesNotContain(await Service().ListRecoverableAsync(100), k =>
            k.TripId == trip && k.MatchingRound == 4);
        Assert.Equal("FENCED", (await Service().OpenStageAsync(trip, 4, 1)).Kind);

        // A replay at the same or a newer transport source cannot resurrect it.
        Assert.Equal("TERMINAL", (await Service().CancelFromTripAsync(trip, 4, 13)).Kind);
        Assert.Equal("TERMINAL", (await Service().CancelFromTripAsync(trip, 4, 14)).Kind);
        Assert.Equal("CANCELLED", (await Service().InspectAsync(trip, 4))!.RoundStatus);
    }

    [Fact]
    public async Task CancellationBeforeIntakeIsDurableAndAdmissionCreatesATerminalRound()
    {
        var trip = Guid.NewGuid();
        var deferred = await Service().CancelFromTripAsync(trip, 4, 13);
        Assert.Equal("DEFERRED", deferred.Kind);
        Assert.Null(await Service().InspectAsync(trip, 4));

        var accepted = await Intake().AcceptAsync(CreateMessage(trip));
        Assert.True(accepted.AckEligible);
        var state = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal("CANCELLED", state.RoundStatus);
        Assert.True(state.CancelRequested);
        Assert.Empty(state.Attempts);
        Assert.DoesNotContain(await Service().ListRecoverableAsync(100), k =>
            k.TripId == trip && k.MatchingRound == 4);
        Assert.Equal("TERMINAL", (await Service().CancelFromTripAsync(trip, 4, 13)).Kind);
    }

    [Fact]
    public async Task RematchWaitsForThePriorRoundInsteadOfDeadLettering()
    {
        var trip = Guid.NewGuid();
        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            Slice2Builders.T0, "rematch-correlation", "release-command", trip.ToString("D"), 20,
            new(trip, 5, Lat, Lon, Guid.NewGuid()));
        var outcome = await Intake().AcceptAsync(message);
        Assert.Equal(IntakeKind.AcceptanceUnknown, outcome.Kind);
        Assert.False(outcome.AckEligible);
        Assert.Null(await Service().InspectAsync(trip, 5));
    }

    [Fact]
    public async Task RematchWithAnUnrelatedReleasedReservationIsRejected()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("rematch-wrong", 100);
        var attempt = Assert.Single((await Service().OpenStageAsync(trip, 4, 0)).State!.Attempts);
        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            Slice2Builders.T0, "rematch-correlation", "release-command", trip.ToString("D"), 20,
            new(trip, 5, Lat, Lon, Guid.NewGuid()));
        var outcome = await Intake().AcceptAsync(message);
        Assert.Equal(IntakeKind.Conflict, outcome.Kind);
        Assert.False(outcome.AckEligible);
        Assert.Null(await Service().InspectAsync(trip, 5));
        Assert.Equal(attempt.ReservationId,
            Assert.Single((await Service().InspectAsync(trip, 4))!.Attempts).ReservationId);
    }

    [Fact]
    public async Task RematchSupersedesAPriorRoundWhenReleaseBeatsItsLocalReservedCommit()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("rematch-race", 100);
        var attempt = Assert.Single((await Service().OpenStageAsync(trip, 4, 0)).State!.Attempts);
        var claims = new MatchingAttemptClaimService(Options(), clock);
        await claims.TryClaimAsync(trip, 4, 0);
        await claims.MarkUnknownAsync(trip, 4, 0, attempt.ReservationId);

        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            Slice2Builders.T0, "rematch-correlation", "release-command", trip.ToString("D"), 20,
            new(trip, 5, Lat, Lon, attempt.ReservationId));
        var accepted = await Intake().AcceptAsync(message);
        Assert.True(accepted.AckEligible);
        var prior = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal("PROCESSING", prior.RoundStatus);
        Assert.True(prior.CancelRequested);
        Assert.NotNull(await Service().InspectAsync(trip, 5));

        // Driver release evidence makes the old attempt conclusive negative.
        // Cancellation then terminalizes without ever starting another attempt.
        await using (var db = new MatchingDbContext(Options()))
            Assert.Equal(1, await db.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE matching_attempts SET status = 'REJECTED'
                WHERE trip_id = {trip} AND matching_round = 4 AND ordinal = 0 AND status = 'UNKNOWN'
                """));
        var finalized = await Service().FinalizeCancellationAsync(trip, 4);
        Assert.Equal("CANCELLED", finalized.Kind);
        Assert.Equal("CANCELLED", (await Service().InspectAsync(trip, 4))!.RoundStatus);
        Assert.Single((await Service().InspectAsync(trip, 4))!.Attempts);
        Assert.Equal("PROCESSING", (await Service().InspectAsync(trip, 5))!.RoundStatus);
        Assert.DoesNotContain(await Service().ListRecoverableAsync(100), k =>
            k.TripId == trip && k.MatchingRound == 4);
    }

    [Fact]
    public async Task TripCancellationWaitsForActiveUncertaintyThenTerminalizes()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("cancel-unknown", 100);
        var attempt = Assert.Single((await Service().OpenStageAsync(trip, 4, 0)).State!.Attempts);
        var claims = new MatchingAttemptClaimService(Options(), clock);
        await claims.TryClaimAsync(trip, 4, 0);
        await claims.MarkUnknownAsync(trip, 4, 0, attempt.ReservationId);

        var waiting = await Service().CancelFromTripAsync(trip, 4, 13);
        Assert.Equal("AWAITING_RECONCILIATION", waiting.Kind);
        Assert.Equal("PROCESSING", waiting.State!.RoundStatus);
        Assert.True(waiting.State.CancelRequested);
        Assert.Contains(await Service().ListRecoverableAsync(100), k =>
            k.TripId == trip && k.MatchingRound == 4);
        Assert.Equal("AWAITING_RECONCILIATION", (await Service().FinalizeCancellationAsync(trip, 4)).Kind);

        // Conclusive lower-level evidence removes the last uncertainty. The
        // fixture writes it directly, as existing reconciliation tests do.
        await using (var db = new MatchingDbContext(Options()))
            Assert.Equal(1, await db.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE matching_attempts SET status = 'REJECTED'
                WHERE trip_id = {trip} AND matching_round = 4 AND ordinal = 0 AND status = 'UNKNOWN'
                """));

        var finalized = await Service().FinalizeCancellationAsync(trip, 4);
        Assert.Equal("CANCELLED", finalized.Kind);
        Assert.Equal("CANCELLED", finalized.State!.RoundStatus);
        Assert.DoesNotContain(await Service().ListRecoverableAsync(100), k =>
            k.TripId == trip && k.MatchingRound == 4);
    }

    [Fact]
    public async Task StageProgressFactsAreWrittenWithTheDurableStageChange()
    {
        var trip = await AcceptedAsync();
        Assert.Equal("OPENED", (await Service().OpenStageAsync(trip, 4, 0)).Kind);
        await using (var db = new MatchingDbContext(Options()))
        {
            var rows = await db.MatchingOutbox.Where(x => x.TripId == trip).ToListAsync();
            var s0 = Assert.Single(rows);
            Assert.Equal("MatchingProgressed", s0.MessageType);
            var envelope = JsonSerializer.Deserialize<MessageEnvelopeV1<MatchingProgressed>>(s0.EnvelopeJson)!;
            envelope.Validate();
            Assert.Equal(s0.MessageId, envelope.MessageId);
            Assert.Equal("S0", envelope.Payload.Stage);
            Assert.Equal("OPEN", envelope.Payload.Status);
            Assert.Equal(envelope.AggregateVersion, envelope.Payload.WorkflowVersion);
            Assert.Equal("PENDING", s0.DeliveryState);
        }

        Assert.Equal("OPENED", (await Service().OpenStageAsync(trip, 4, 1)).Kind);
        await using (var db = new MatchingDbContext(Options()))
        {
            var progress = await db.MatchingOutbox.Where(x => x.TripId == trip)
                .OrderBy(x => x.EnvelopeJson).ToListAsync();
            Assert.Equal(3, progress.Count);
            var parsed = progress.Select(x =>
                JsonSerializer.Deserialize<MessageEnvelopeV1<MatchingProgressed>>(x.EnvelopeJson)!).ToList();
            Assert.Contains(parsed, p => p.Payload.Stage == "S0" && p.Payload.Status == "EXHAUSTED");
            Assert.Contains(parsed, p => p.Payload.Stage == "S1" && p.Payload.Status == "OPEN");
            Assert.Equal(parsed.Select(p => p.AggregateVersion!.Value).Distinct().Count(), parsed.Count);
        }

        Assert.Equal("OPENED", (await Service().OpenStageAsync(trip, 4, 2)).Kind);
        var ready = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal("NO_DRIVER", (await Service().CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion)).State!.RoundStatus);
        await using var final = new MatchingDbContext(Options());
        var terminal = await final.MatchingOutbox.Where(x => x.TripId == trip && x.MessageType == "MatchingFailed").SingleAsync();
        var terminalEnvelope = JsonSerializer.Deserialize<MessageEnvelopeV1<MatchingFailed>>(terminal.EnvelopeJson)!;
        terminalEnvelope.Validate();
        Assert.Equal(terminal.MessageId, terminalEnvelope.MessageId);
        var progressAfterTerminal = (await final.MatchingOutbox.Where(x =>
                x.TripId == trip && x.MessageType == "MatchingProgressed")
            .Select(x => x.EnvelopeJson).ToListAsync())
            .Select(json => JsonSerializer.Deserialize<MessageEnvelopeV1<MatchingProgressed>>(json)!)
            .ToList();
        Assert.Contains(progressAfterTerminal, p =>
            p.Payload.Stage == "S2" && p.Payload.Status == "EXHAUSTED");
    }

    [Fact]
    public async Task TerminalCommitLossRecoversStableOutgoingIdentity()
    {
        var trip = await AcceptedAsync();
        for (int n = 0; n < 3; n++) await Service().OpenStageAsync(trip, 4, n);
        var ready = (await Service().InspectAsync(trip, 4))!;
        // Read transactions commit first; inject only after the terminal write.
        await Assert.ThrowsAsync<NpgsqlException>(() => Service(interceptor: new LostWriteCommit()).CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion));
        var replay = await Service().CompleteNoDriverAsync(trip, 4, ready.WorkflowVersion);
        Assert.Equal("REPLAY", replay.Kind);
        await using var db = new MatchingDbContext(Options());
        Assert.Equal(replay.State!.ResultIdentity, (await db.MatchingOutbox.SingleAsync(x =>
            x.TripId == trip && x.MessageType == "MatchingFailed")).MessageId);
    }

    [Fact]
    public async Task CancellationDuringDiscoveryFencesStageAndNewClaims()
    {
        var trip = await AcceptedAsync();
        await SeedAsync("cancel", 100);
        var discovery = new WrappedDiscovery(new CandidateDiscoveryAdapter(redis.Mux), async () =>
        {
            Assert.Equal("CANCELLATION_OBSERVED", (await Service().ObserveCancellationAsync(trip, 4, 13)).Kind);
        });
        var result = await Service(discovery).OpenStageAsync(trip, 4, 0);
        Assert.Equal("STALE_OR_FENCED", result.Kind);
        Assert.True(result.State!.CancelRequested);
        Assert.Empty(result.State.Stages);
        Assert.Equal("STALE_SOURCE_VERSION", (await Service().ObserveCancellationAsync(trip, 4, 12)).Kind);
        Assert.Equal("FENCED", (await Service().OpenStageAsync(trip, 4, 0)).Kind);
    }

    [Fact]
    public async Task PermissionUnknownCannotOpenStageOrExhaustRound()
    {
        var trip = await AcceptedAsync();
        Assert.Equal("PERMISSION_UNCONFIRMED", (await Service(gate: new Permit(CandidateStartVerdict.Unknown)).OpenStageAsync(trip, 4, 0)).Kind);
        for (int n = 0; n < 3; n++) await Service().OpenStageAsync(trip, 4, n);
        var state = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal("PERMISSION_UNCONFIRMED", (await Service(gate: new Permit(CandidateStartVerdict.NotPermitted)).CompleteNoDriverAsync(trip, 4, state.WorkflowVersion)).Kind);
        Assert.Equal("PROCESSING", (await Service().InspectAsync(trip, 4))!.RoundStatus);
    }

    [Fact]
    public async Task AcceptedUnstartedInputIsDurablyDiscoverableAfterRestart()
    {
        var trip = await AcceptedAsync();
        Assert.Contains(await Service().ListRecoverableAsync(100), k => k.TripId == trip && k.CurrentStage == -1);
        var state = (await Service().InspectAsync(trip, 4))!;
        Assert.Equal("ACCEPTED", state.Progress);
        Assert.Null(state.ToProgressed());
        Assert.Empty(state.Stages);
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task ContradictoryStageIntervalsOrPolicyFailLoudly(bool corruptPolicy)
    {
        var trip = await AcceptedAsync();
        await SeedAsync("validate", 100);
        await Service().OpenStageAsync(trip, 4, 0);
        await using var db = new MatchingDbContext(Options());
        if (corruptPolicy)
        {
            var policy = JsonSerializer.Serialize(Policy.S0 with { CandidateBudget = 2 });
            await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE matching_stages SET \"PolicyJson\" = CAST({policy} AS jsonb) WHERE \"TripId\" = {trip}");
        }
        else await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE matching_stages SET \"StartOrdinal\" = 1 WHERE \"TripId\" = {trip}");
        await Assert.ThrowsAsync<InvalidOperationException>(() => Service().InspectAsync(trip, 4));
    }

    [Fact]
    public async Task StageCannotSkipOrGoBackAndTerminalInvocationRequiresCurrentRevision()
    {
        var trip = await AcceptedAsync();
        Assert.Equal("STAGE_ORDER", (await Service().OpenStageAsync(trip, 4, 1)).Kind);
        for (int n = 0; n < 3; n++) await Service().OpenStageAsync(trip, 4, n);
        Assert.Equal("STALE_OR_FENCED", (await Service().CompleteNoDriverAsync(trip, 4, 0)).Kind);
        Assert.Equal("REPLAY", (await Service().OpenStageAsync(trip, 4, 0)).Kind);
        Assert.Equal(2, (await Service().InspectAsync(trip, 4))!.StageNo);
    }

    [Fact]
    public async Task DefaultHostHasNoMatchingWorkerOrUnauthenticatedIntakeRoute()
    {
        using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(b => b
            .UseSetting("ConnectionStrings:MatchingDatabase", pg.ConnectionString));
        using var scope = factory.Services.CreateScope();
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<RideRequestedIntakeService>());
        Assert.NotNull(scope.ServiceProvider.GetRequiredService<ProgressiveMatchingService>());
        Assert.DoesNotContain(factory.Services.GetServices<IHostedService>(), s => s.GetType().Assembly == typeof(ProgressiveMatchingService).Assembly);
        var gate = scope.ServiceProvider.GetRequiredService<ICandidateStartGate>();
        Assert.Equal(CandidateStartVerdict.NotPermitted, await gate.CheckAsync(Guid.NewGuid(), 4, default));
        Assert.Equal(HttpStatusCode.NotFound, (await factory.CreateClient().PostAsync("/ride-requested", new StringContent("{}"))).StatusCode);
    }

    private sealed class Permit(CandidateStartVerdict verdict = CandidateStartVerdict.Permitted) : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) => Task.FromResult(verdict);
    }
    private sealed class RejectDiscovery : ICandidateDiscoverySource
    {
        public Task<DiscoveryOutcome> DiscoverAsync(double a, double b, MatchingPolicy p, DateTime t, CancellationToken ct = default) =>
            throw new InvalidOperationException("Replay must not discover.");
    }
    private sealed class WrappedDiscovery(ICandidateDiscoverySource inner, Func<Task> after) : ICandidateDiscoverySource
    {
        public async Task<DiscoveryOutcome> DiscoverAsync(double a, double b, MatchingPolicy p, DateTime t, CancellationToken ct = default)
        { var result = await inner.DiscoverAsync(a, b, p, t, ct); await after(); return result; }
    }
    private sealed class SaveBarrier : DbTransactionInterceptor
    {
        private int count;
        private readonly TaskCompletionSource both = Signal();
        public override async ValueTask<DbTransaction> TransactionStartedAsync(DbConnection connection, TransactionEndEventData data, DbTransaction result, CancellationToken ct = default)
        {
            if (Interlocked.Increment(ref count) == 2) both.TrySetResult();
            await both.Task.WaitAsync(TimeSpan.FromSeconds(20), ct);
            return result;
        }
    }
    private sealed class ReceiptInsertBarrier(System.Collections.Concurrent.ConcurrentDictionary<int, byte> connectionIds) : DbCommandInterceptor
    {
        private readonly TaskCompletionSource both = Signal();
        private int arrivals;
        public override async ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(DbCommand command, CommandEventData data,
            InterceptionResult<int> result, CancellationToken ct = default)
        {
            if (command.CommandText.Contains("INSERT INTO matching_receipts", StringComparison.Ordinal) &&
                Interlocked.Increment(ref arrivals) <= 2)
            {
                connectionIds.TryAdd(((NpgsqlConnection)command.Connection!).ProcessID, 0);
                if (arrivals == 2) both.TrySetResult();
                await both.Task.WaitAsync(TimeSpan.FromSeconds(20), ct);
            }
            return result;
        }
    }
    private sealed class InputProposalBarrier(System.Collections.Concurrent.ConcurrentDictionary<int, byte> connectionIds) : SaveChangesInterceptor
    {
        private readonly TaskCompletionSource both = Signal();
        private int arrivals;
        public override async ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData data,
            InterceptionResult<int> result, CancellationToken ct = default)
        {
            if (Interlocked.Increment(ref arrivals) <= 2)
            {
                connectionIds.TryAdd(((NpgsqlConnection)data.Context!.Database.GetDbConnection()).ProcessID, 0);
                if (arrivals == 2) both.TrySetResult();
                await both.Task.WaitAsync(TimeSpan.FromSeconds(20), ct);
            }
            return result;
        }
    }
    private sealed class BeforeRoundLookup(Func<Task> before) : DbCommandInterceptor
    {
        private int invoked;
        public override async ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(DbCommand command,
            CommandEventData data, InterceptionResult<DbDataReader> result, CancellationToken ct = default)
        {
            if (command.CommandText.Contains("SELECT EXISTS", StringComparison.Ordinal) &&
                command.CommandText.Contains("matching_rounds", StringComparison.Ordinal) &&
                Interlocked.CompareExchange(ref invoked, 1, 0) == 0) await before();
            return result;
        }
    }
    private sealed class FailAfterSave : SaveChangesInterceptor
    {
        public override ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData data, int result, CancellationToken ct = default) =>
            throw new InvalidOperationException("test fault after database writes before commit");
    }
    private sealed class LostCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction tx, TransactionEndEventData data, CancellationToken ct = default) =>
            throw new NpgsqlException("test fault after durable commit");
    }
    private sealed class LostWriteCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction tx, TransactionEndEventData data, CancellationToken ct = default)
        {
            if (data.Context!.ChangeTracker.Entries<MatchingOutboxRecord>().Any()) throw new NpgsqlException("test fault after terminal commit");
            return Task.CompletedTask;
        }
    }
    private sealed class LostStageWriteCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction tx, TransactionEndEventData data, CancellationToken ct = default)
        {
            if (data.Context!.ChangeTracker.Entries<MatchingStageRecord>().Any()) throw new NpgsqlException("test fault after stage commit");
            return Task.CompletedTask;
        }
    }
}
