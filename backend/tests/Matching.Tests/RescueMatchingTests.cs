using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class RescueMatchingTests(MatchingPostgresFixture pg)
{
    private DbContextOptions<MatchingDbContext> Options => new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(pg.ConnectionString).Options;
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);

    private MatchingRoundService Rounds() => new(Options,
        StubDiscoverySource.Fixed(Slice2Builders.Discovered(null, Slice2Builders.Raw("rescue-driver", 30))),
        MatchingPolicy.Default, clock);

    private async Task<ClaimedAttempt> SeedAsync()
    {
        var round = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(await Rounds().GetOrCreateAsync(Guid.NewGuid(), 4, 10, 106));
        var attempt = Assert.Single(round.Attempts);
        return new(round.TripId, 4, 0, attempt.DriverId, attempt.ReservationId, attempt.ObservedDriverVersion);
    }

    [Theory]
    [InlineData(4, 6, "exact")]
    [InlineData(int.MaxValue, int.MaxValue, "exact")]
    [InlineData(int.MaxValue, 0, "exact")]
    [InlineData(4, 5, "different")]
    [InlineData(4, 5, "not-a-guid")]
    public async Task ReplacementRejectsSkippedOverflowedOrContradictorySourceBinding(int oldRound, int newRound, string causation)
    {
        var old = new ClaimedAttempt(Guid.NewGuid(), oldRound, 0, "old-driver", Guid.NewGuid(), 7);
        var request = new ReplacementRoundRequest(old, newRound, Guid.NewGuid(), 10);
        var message = Message(old.TripId, newRound, 10) with { CausationId = causation switch
        {
            "exact" => request.SourceOperationId.ToString("D"),
            "different" => Guid.NewGuid().ToString("D"),
            _ => causation
        } };
        var intake = new RideRequestedIntakeService(Options, ProgressiveMatchingPolicy.Default, clock);
        Assert.Equal(IntakeKind.Invalid, (await intake.AcceptReplacementAsync(message, request)).Kind);
        await using var db = new MatchingDbContext(Options);
        Assert.False(await db.MatchingRounds.AnyAsync(r => r.TripId == old.TripId));
        Assert.False(await db.MatchingReceipts.AnyAsync(r => r.TripId == old.TripId));
    }

    [Fact]
    public async Task LegacyIngressRejectsAnotherRoundAndReplaysImmutableFirstRound()
    {
        var old = await SeedAsync();
        Assert.IsType<MatchingRoundOutcome.ValidationFailure>(await Rounds().GetOrCreateAsync(old.TripId, 9, 10, 106));
        var replay = Assert.IsType<MatchingRoundOutcome.CanonicalRound>(await Rounds().GetOrCreateAsync(old.TripId, 4, 10, 106));
        Assert.Equal(old.ReservationId, Assert.Single(replay.Attempts).ReservationId);
        await using var db = new MatchingDbContext(Options);
        Assert.Single(await db.MatchingRounds.Where(r => r.TripId == old.TripId).ToListAsync());
    }

    [Fact]
    public async Task ConcurrentDifferentRoundProposalsCannotBothCommit()
    {
        var trip = Guid.NewGuid();
        var both = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var count = 0;
        var discovery = new StubDiscoverySource(_ => Slice2Builders.Discovered(null), async ct =>
        {
            if (Interlocked.Increment(ref count) == 2) both.TrySetResult();
            await both.Task.WaitAsync(TimeSpan.FromSeconds(20), ct);
        });
        var rounds = new MatchingRoundService(Options, discovery, MatchingPolicy.Default, clock);
        var results = await Task.WhenAll(rounds.GetOrCreateAsync(trip, 4, 10, 106), rounds.GetOrCreateAsync(trip, 5, 10, 106));
        Assert.Single(results.OfType<MatchingRoundOutcome.CanonicalRound>());
        Assert.Single(results.OfType<MatchingRoundOutcome.ValidationFailure>());
        await using var db = new MatchingDbContext(Options);
        Assert.Single(await db.MatchingRounds.Where(r => r.TripId == trip).ToListAsync());
    }

    [Fact]
    public async Task CandidateBarrierRechecksPermissionAndCarriesExactIdentity()
    {
        var id = await SeedAsync();
        var gate = new Gate();
        var driver = new Authority();
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var resume = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var hooks = new MatchingFaultpoints { AfterCandidateReadBeforeReserve = async (observed, ct) =>
        {
            Assert.Equal(id, observed);
            entered.TrySetResult();
            await resume.Task.WaitAsync(ct);
        } };
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, gate, clock, hooks);
        var work = execution.StartAsync(id.TripId, id.MatchingRound, id.Ordinal, deadline.Token);
        try
        {
            await entered.Task.WaitAsync(deadline.Token);
            Assert.False(work.IsCompleted);
            Assert.Equal(0, driver.Reserves);
            gate.Verdict = CandidateStartVerdict.NotPermitted;
        }
        finally { resume.TrySetResult(); }
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await work).Kind);
        Assert.Equal(0, driver.Reserves);
        await using (var db = new MatchingDbContext(Options))
            Assert.Equal(MatchingAttemptStatuses.InFlight, (await db.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId)).Status);
        gate.Verdict = CandidateStartVerdict.Permitted;
        driver.NotObservedUntilReserved = true;
        Assert.Equal(AttemptExecutionKind.Reserved, (await execution.ReconcileAsync(id.TripId, 4, 0, retryNotObserved: true)).Kind);
        Assert.Equal(AttemptExecutionKind.LocalState, (await execution.ReconcileAsync(id.TripId, 4, 0, retryNotObserved: true)).Kind);
        Assert.Equal(1, driver.Reserves);
        Assert.Equal(id, driver.LastReserve);
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task CandidateBoundaryRechecksLocalCancellationOrConcurrentFinalization(bool cancel)
    {
        var id = await SeedAsync();
        var driver = new Authority();
        var gate = new Gate();
        var hooks = new MatchingFaultpoints { AfterCandidateReadBeforeReserve = async (observed, ct) =>
        {
            Assert.Equal(id, observed);
            if (cancel)
            {
                await using var db = new MatchingDbContext(Options);
                var row = await db.MatchingRounds.SingleAsync(r => r.TripId == id.TripId, ct);
                row.ObserveCancellation(12, Slice2Builders.T0.UtcDateTime);
                await db.SaveChangesAsync(ct);
            }
            else
            {
                var sibling = new MatchingReservationExecutionService(Options, new(Options, clock), driver, gate, clock);
                Assert.Equal(AttemptExecutionKind.Reserved, (await sibling.ReconcileAsync(id.TripId, 4, 0, ct: ct)).Kind);
            }
        } };
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, gate, clock, hooks);
        Assert.Equal(AttemptExecutionKind.StaleObservation, (await execution.StartAsync(id.TripId, 4, 0)).Kind);
        Assert.Equal(0, driver.Reserves);
    }

    [Fact]
    public async Task TimeoutBarrierObservesDurableUnknownAndReconcilesSameIdentity()
    {
        var id = await SeedAsync();
        var driver = new Authority { LoseReserveResponse = true };
        var gate = new Gate();
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var resume = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var hooks = new MatchingFaultpoints { AfterReserveTimeoutBeforeReconcile = async (observed, ct) =>
        {
            Assert.Equal(id, observed);
            entered.TrySetResult();
            await resume.Task.WaitAsync(ct);
        } };
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, gate, clock, hooks);
        var work = execution.StartAsync(id.TripId, id.MatchingRound, id.Ordinal, deadline.Token);
        try
        {
            await entered.Task.WaitAsync(deadline.Token);
            await using var db = new MatchingDbContext(Options);
            var row = await db.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId);
            Assert.Equal(MatchingAttemptStatuses.Unknown, row.Status);
            Assert.False(work.IsCompleted);
            Assert.Equal(0, driver.Queries);
        }
        finally { resume.TrySetResult(); }
        Assert.Equal(AttemptExecutionKind.Unresolved, (await work).Kind);
        var result = await execution.ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal, ct: deadline.Token);
        Assert.Equal(AttemptExecutionKind.Reserved, result.Kind);
        Assert.Equal(id, result.Identity);
        Assert.Equal(1, driver.Reserves);
        Assert.Equal(1, driver.Queries);
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task CandidateHookCancellationOrFailureNeverReserves(bool cancel)
    {
        var id = await SeedAsync();
        var driver = new Authority();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var hooks = new MatchingFaultpoints { AfterCandidateReadBeforeReserve = (_, ct) =>
        {
            if (cancel) { deadline.Cancel(); ct.ThrowIfCancellationRequested(); }
            throw new InvalidOperationException("controlled fault");
        } };
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, new Gate(), clock, hooks);
        if (cancel) await Assert.ThrowsAnyAsync<OperationCanceledException>(() => execution.StartAsync(id.TripId, 4, 0, deadline.Token));
        else await Assert.ThrowsAsync<InvalidOperationException>(() => execution.StartAsync(id.TripId, 4, 0, deadline.Token));
        Assert.Equal(0, driver.Reserves);
    }

    [Fact]
    public async Task DefaultHooksDoNotBlockAndDiagnosticsDoNotInferTripRecovery()
    {
        var id = await SeedAsync();
        var driver = new Authority();
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, new Gate(), clock);
        Assert.Equal(AttemptExecutionKind.Reserved, (await execution.StartAsync(id.TripId, 4, 0)).Kind);
        var view = await new MatchingRecoveryDiagnostics(Options).InspectAsync(id.TripId, 4);
        Assert.NotNull(view);
        Assert.Null(view.Recovering);
        Assert.Null(view.CurrentTripRound);
        Assert.Equal("trip-authority-unavailable", view.RecoveryAuthority);
        Assert.False(view.LocallySuperseded);
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task TimeoutHookCancellationOrFailurePreservesDurableUnknown(bool cancel)
    {
        var id = await SeedAsync();
        var driver = new Authority { LoseReserveResponse = true };
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var hooks = new MatchingFaultpoints { AfterReserveTimeoutBeforeReconcile = (observed, ct) =>
        {
            Assert.Equal(id, observed);
            if (cancel) { deadline.Cancel(); ct.ThrowIfCancellationRequested(); }
            throw new InvalidOperationException("controlled timeout hook fault");
        } };
        var execution = new MatchingReservationExecutionService(Options, new(Options, clock), driver, new Gate(), clock, hooks);
        if (cancel) await Assert.ThrowsAnyAsync<OperationCanceledException>(() => execution.StartAsync(id.TripId, 4, 0, deadline.Token));
        else await Assert.ThrowsAsync<InvalidOperationException>(() => execution.StartAsync(id.TripId, 4, 0, deadline.Token));
        await using var db = new MatchingDbContext(Options);
        Assert.Equal(MatchingAttemptStatuses.Unknown, (await db.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId)).Status);
        Assert.Equal(1, driver.Reserves);
        Assert.Equal(0, driver.Queries);
    }

    [Fact]
    public void ProductionConstructorsCannotReceiveFaultCallbacks()
    {
        Assert.All(typeof(MatchingReservationExecutionService).GetConstructors(), constructor =>
            Assert.DoesNotContain(constructor.GetParameters(), p => p.ParameterType == typeof(MatchingFaultpoints)));
        Assert.All(typeof(RideRequestedIntakeService).GetConstructors(), constructor =>
            Assert.DoesNotContain(constructor.GetParameters(), p => p.ParameterType == typeof(ITripReplacementAuthority)));
    }

    [Fact]
    public async Task RescueMigrationPreservesLegacyInputAndRefusesToEraseAdmissionLineage()
    {
        var name = "rescue_migration_" + Guid.NewGuid().ToString("N");
        await using (var conn = new NpgsqlConnection(pg.ConnectionString))
        {
            await conn.OpenAsync();
            await using var command = new NpgsqlCommand($"CREATE DATABASE \"{name}\"", conn);
            await command.ExecuteNonQueryAsync();
        }
        var options = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = name }.ConnectionString).Options;
        await using var db = new MatchingDbContext(options);
        await db.Database.MigrateAsync();
        Assert.False(db.Database.HasPendingModelChanges());
        await db.GetService<IMigrator>().MigrateAsync("20261022020732_AddMatchingOutboxDelivery");
        var trip = Guid.NewGuid();
        var message = Message(trip, 4, 9);
        var policy = ProgressiveMatchingPolicy.Default;
        var now = Slice2Builders.T0.UtcDateTime;
        var initial = policy.S0;
        var legacyRound = MatchingRoundRecord.Create(trip, 4, initial.RankingConfigVersion, now, initial.RadiusMeters,
            initial.CandidateBudget, initial.FreshnessThreshold.TotalSeconds, initial.RequiredCapability, "{}", now);
        legacyRound.EnableProgressive();
        db.MatchingRounds.Add(legacyRound);
        await db.SaveChangesAsync();
        // Seed the accepted W10 schema directly: the latest EF input model has a
        // column that intentionally does not exist until the forward upgrade.
        static string Fingerprint<T>(T value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(value))));
        var business = Fingerprint(new { Facts = message.Payload, SourceVersion = message.AggregateVersion });
        var envelope = Fingerprint(message);
        var policyJson = JsonSerializer.Serialize(policy);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO matching_inputs ("TripId", "MatchingRound", "PickupLatitude", "PickupLongitude", "SourceVersion", "MessageId",
                "CorrelationId", "CausationId", "BusinessFingerprint", "PolicyJson", "AcceptedAt")
            VALUES ({trip}, 4, 10, 106, 9, {message.MessageId}, {message.CorrelationId}, {message.CausationId}, {business}, CAST({policyJson} AS jsonb), {now});
            INSERT INTO matching_receipts ("MessageId", "TripId", "MatchingRound", "MessageFingerprint", "Result", "AcceptedAt")
            VALUES ({message.MessageId}, {trip}, 4, {envelope}, 'ACCEPTED', {now});
            """);
        await db.Database.MigrateAsync();
        Assert.False(db.Database.HasPendingModelChanges());
        var after = await db.MatchingInputs.AsNoTracking().SingleAsync();
        Assert.Equal(business, after.BusinessFingerprint);
        Assert.Equal(JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(policyJson), JsonSerializer.Deserialize<ProgressiveMatchingPolicy>(after.PolicyJson));
        Assert.Equal(message.MessageId, after.MessageId);
        Assert.Null(after.RescueAdmissionJson);
        Assert.Equal(envelope, (await db.MatchingReceipts.AsNoTracking().SingleAsync()).MessageFingerprint);
        var intake = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, clock);
        Assert.Equal(IntakeKind.Replay, (await intake.AcceptAsync(message)).Kind);

        var stages = new ProgressiveMatchingService(options,
            StubDiscoverySource.Fixed(Slice2Builders.Discovered(null, Slice2Builders.Raw("rescue-driver", 30))), new Gate(), clock);
        Assert.Equal("OPENED", (await stages.OpenStageAsync(trip, 4, 0)).Kind);
        var attempt = await db.MatchingAttempts.AsNoTracking().SingleAsync();
        var old = new ClaimedAttempt(trip, 4, 0, attempt.DriverId, attempt.ReservationId, attempt.ObservedDriverVersion);
        var request = new ReplacementRoundRequest(old, 5, Guid.NewGuid(), 10);
        var proof = new ExactReleaseObservation(old, Slice2Builders.T0.UtcDateTime);
        var permission = new ReplacementRoundPermission(request, proof);
        var replacement = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, clock,
            new ReplacementAuthority(permission), new RescueCleanupObserver(new ReleasedAuthority(proof)));
        var newMessage = Message(trip, 5, 10) with { CausationId = request.SourceOperationId.ToString("D") };
        Assert.Equal(IntakeKind.Conflict, (await intake.AcceptReplacementAsync(newMessage, request)).Kind);
        Assert.Equal(IntakeKind.Accepted, (await replacement.AcceptReplacementAsync(newMessage, request)).Kind);
        Assert.Equal(IntakeKind.Replay, (await intake.AcceptReplacementAsync(newMessage, request)).Kind);
        await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>().MigrateAsync("20261022020732_AddMatchingOutboxDelivery"));
        Assert.NotNull((await db.MatchingInputs.AsNoTracking().SingleAsync(x => x.MatchingRound == 5)).RescueAdmissionJson);
        Assert.False(db.Database.HasPendingModelChanges());
    }

    private static MessageEnvelopeV1<RideRequested> Message(Guid trip, int round, long version) =>
        new(Guid.NewGuid(), "RideRequested", 1, Slice2Builders.T0, "rescue-correlation", "source-operation",
            trip.ToString("D"), version, new(trip, round, 10, 106));

    private sealed class ReplacementAuthority(ReplacementRoundPermission permission) : ITripReplacementAuthority
    {
        public Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct) =>
            Task.FromResult(ReplacementAuthorityCheck.Grant(permission));
    }

    private sealed class ReleasedAuthority(ExactReleaseObservation proof) : IDriverReservationAuthority
    {
        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct) =>
            Task.FromResult<ReservationQueryReply>(new ReservationQueryReply.HistoricallyReleased(proof.Identity.DriverId,
                proof.Identity.TripId, proof.Identity.ReservationId, proof.ReleasedAt));
        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt id, CancellationToken ct) =>
            throw new InvalidOperationException("Cleanup observation cannot reserve.");
    }

    private sealed class Gate : ICandidateStartGate
    {
        internal CandidateStartVerdict Verdict = CandidateStartVerdict.Permitted;
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) => Task.FromResult(Verdict);
    }

    private sealed class Authority : IDriverReservationAuthority
    {
        internal int Reserves;
        internal int Queries;
        internal bool LoseReserveResponse;
        internal bool NotObservedUntilReserved;
        internal ClaimedAttempt? LastReserve;
        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt id, CancellationToken ct)
        {
            Interlocked.Increment(ref Reserves);
            LastReserve = id;
            if (LoseReserveResponse) throw new TimeoutException("controlled response loss at test port");
            return Task.FromResult<ReservationReserveReply>(new ReservationReserveReply.Reserved(id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1));
        }
        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct)
        {
            Interlocked.Increment(ref Queries);
            if (NotObservedUntilReserved && Reserves == 0)
                return Task.FromResult<ReservationQueryReply>(new ReservationQueryReply.NotObserved(id.DriverId, id.TripId, id.ReservationId));
            return Task.FromResult<ReservationQueryReply>(new ReservationQueryReply.CurrentlyOwned(id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1));
        }
    }
}
