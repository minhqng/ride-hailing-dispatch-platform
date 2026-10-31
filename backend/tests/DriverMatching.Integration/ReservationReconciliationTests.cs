extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class ReservationReconciliationTests(ReservationReconciliationFixture fixture)
{
    private MatchingAttemptClaimService Claims => new(fixture.MatchingOptions, TimeProvider.System);
    private MatchingReservationExecutionService Service(IDriverReservationAuthority authority, ICandidateStartGate? gate = null) =>
        new(fixture.MatchingOptions, Claims, authority, gate ?? new TestCandidateStartGate(), TimeProvider.System);
    private ReservationAuthorityAdapter Authority() => new(fixture.DriverOptions);
    private static TaskCompletionSource Signal() => new(TaskCreationOptions.RunContinuationsAsynchronously);

    private async Task<MatchingAttemptRecord> AttemptAsync(ClaimedAttempt id)
    {
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        return await db.MatchingAttempts.AsNoTracking().SingleAsync(a => a.TripId == id.TripId && a.MatchingRound == id.MatchingRound && a.Ordinal == id.Ordinal);
    }

    private async Task<DriverRecord> DriverAsync(ClaimedAttempt id)
    {
        await using var db = new DriverDbContext(fixture.DriverOptions);
        return await db.Drivers.AsNoTracking().SingleAsync(a => a.DriverId == id.DriverId);
    }

    private async Task UnknownAsync(ClaimedAttempt id)
    {
        Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await Claims.TryClaimAsync(id.TripId, id.MatchingRound, id.Ordinal));
        Assert.IsType<MatchingAttemptUnknownOutcome.MarkedUnknown>(await Claims.MarkUnknownAsync(id.TripId, id.MatchingRound, id.Ordinal, id.ReservationId));
    }

    [Fact]
    public async Task ClaimBeforeReserve_ExactSuccessFinalizesOnlyAttempt()
    {
        var ids = await fixture.SeedAsync();
        var id = ids[0];
        var authority = Authority();
        authority.ReserveHook = async (sent, ct) =>
        {
            Assert.Equal(id, sent);
            var persisted = await AttemptAsync(id);
            Assert.Equal("IN_FLIGHT", persisted.Status);
            Assert.Equal(sent.ReservationId, persisted.ReservationId);
            return await authority.ReserveRealAsync(sent, ct);
        };
        var result = await Service(authority).StartAsync(id.TripId, 7, 0);
        Assert.Equal(AttemptExecutionKind.Reserved, result.Kind);
        Assert.Equal(4, result.DriverVersion);
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await DriverAsync(id)).ReservationId);
        Assert.Single(authority.Reserves);
        Assert.Empty(authority.Queries);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal("PROCESSING", (await db.MatchingRounds.SingleAsync(x => x.TripId == id.TripId)).Status);
    }

    [Fact]
    public async Task CurrentlyOwned_ReconcilesWithoutReserve_AndTerminalReplayDoesNotWrite()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(id));
        var service = Service(authority);
        Assert.Equal(AttemptExecutionKind.Reserved, (await service.ReconcileAsync(id.TripId, 7, 0)).Kind);
        var before = await AttemptAsync(id);
        Assert.Equal("RESERVED", before.Status);
        Assert.Equal(AttemptExecutionKind.LocalState, (await service.ReconcileAsync(id.TripId, 7, 0, true)).Kind);
        Assert.Equal(before.UpdatedAt, (await AttemptAsync(id)).UpdatedAt);
        Assert.Empty(authority.Reserves);
        Assert.Single(authority.Queries);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task NotObserved_BoundedRetryUsesOriginalIdentity_ForFreshAndReplaySuccess(bool originalCommits)
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        authority.QueryHook = async (sent, ct) =>
        {
            var snapshot = await authority.QueryRealAsync(sent, ct);
            Assert.IsType<ReservationQueryReply.NotObserved>(snapshot);
            if (originalCommits) Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(sent, ct));
            return snapshot;
        };
        var result = await Service(authority).ReconcileAsync(id.TripId, 7, 0, true);
        Assert.Equal(AttemptExecutionKind.Reserved, result.Kind);
        Assert.Equal(id, Assert.Single(authority.Queries));
        Assert.Equal(id, Assert.Single(authority.Reserves));
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Equal(4, (await DriverAsync(id)).Version);
    }

    [Fact]
    public async Task HistoricallyReleased_IsConclusiveLoser_ProgressionStillRequiresPermission()
    {
        var ids = await fixture.SeedAsync();
        var id = ids[0];
        await UnknownAsync(id);
        var authority = Authority();
        await authority.ReserveRealAsync(id);
        var release = new ReleaseDriverService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
        Assert.IsType<ReleaseDriverOutcome.Released>(await release.ReleaseAsync(new(id.DriverId, id.TripId, id.ReservationId)));
        var gate = new TestCandidateStartGate { Verdict = CandidateStartVerdict.NotPermitted };
        var service = Service(authority, gate);
        Assert.Equal(AttemptExecutionKind.Rejected, (await service.ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("REJECTED", (await AttemptAsync(id)).Status);
        var consumed = Assert.IsType<ReservationReserveReply.DifferentReservationConflict>(
            await authority.ReserveRealAsync(id with { ObservedDriverVersion = 5 }));
        Assert.Equal("already-consumed", consumed.Reason); // even a fresh OCC version cannot resurrect R
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await service.StartAsync(id.TripId, 7, 1)).Kind);
        Assert.Empty(authority.Reserves);
        gate.Verdict = CandidateStartVerdict.Permitted;
        Assert.Equal(AttemptExecutionKind.Reserved, (await service.StartAsync(id.TripId, 7, 1)).Kind);
        Assert.Equal(ids[1], Assert.Single(authority.Reserves));
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        Assert.NotNull((await driver.ReservationHistory.SingleAsync(h => h.ReservationId == id.ReservationId)).ReleasedAt);
    }

    [Theory]
    [InlineData("contradictory-trip-binding")]
    [InlineData("reservation-identity-unique")]
    [InlineData("active-trip-owned")]
    public async Task DurableIdentityConflict_RemainsObservableAndFenced(string reason)
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        // Obtain each token from the real Driver service, never a textual HTTP error.
        var foreign = id with { TripId = Guid.NewGuid() };
        if (reason == "active-trip-owned")
        {
            var other = (await fixture.SeedAsync())[0];
            await authority.ReserveRealAsync(other with { TripId = id.TripId });
        }
        else if (reason == "reservation-identity-unique")
        {
            var other = (await fixture.SeedAsync())[0];
            await authority.ReserveRealAsync(other with { ReservationId = id.ReservationId });
        }
        else await authority.ReserveRealAsync(foreign);
        var result = await Service(authority).StartAsync(id.TripId, 7, 0);
        Assert.Equal(AttemptExecutionKind.InvariantError, result.Kind);
        Assert.Equal(reason, result.Reason);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(await Claims.TryClaimAsync(id.TripId, 7, 1));
        var query = await Service(authority).ReconcileAsync(id.TripId, 7, 0);
        if (reason != "active-trip-owned") Assert.Equal(AttemptExecutionKind.InvariantError, query.Kind);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
    }

    [Fact]
    public async Task ValidationFailure_IsObservableAndCannotMintIdentity()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        authority.ReserveHook = async (_, ct) =>
        {
            var failure = Assert.IsType<ReserveDriverOutcome.ValidationFailure>(
                await authority.ReserveService.ReserveAsync(new("", id.TripId, id.ReservationId, 3), ct));
            return new ReservationReserveReply.ValidationFailure(failure.Reason);
        };
        var service = Service(authority);
        Assert.Equal(AttemptExecutionKind.ValidationFailure, (await service.StartAsync(Guid.Empty, 7, 0)).Kind);
        Assert.Empty(authority.Reserves);
        Assert.Equal(AttemptExecutionKind.ValidationFailure, (await service.StartAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await AttemptAsync(id)).ReservationId);
        Assert.Equal("AVAILABLE", (await DriverAsync(id)).Status);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(await Claims.TryClaimAsync(id.TripId, 7, 1));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task DependencyOrTimeout_PreservesUnknownAndBlocksNext(bool timeout)
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        authority.ReserveHook = (_, _) => timeout
            ? Task.FromException<ReservationReserveReply>(new TimeoutException())
            : Task.FromResult<ReservationReserveReply>(new ReservationReserveReply.DependencyUnavailable("degraded:driver-db-unavailable"));
        var result = await Service(authority).StartAsync(id.TripId, 7, 0);
        Assert.Equal(timeout ? AttemptExecutionKind.Unresolved : AttemptExecutionKind.DependencyUnavailable, result.Kind);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(await Claims.TryClaimAsync(id.TripId, 7, 1));
        Assert.Equal(id, Assert.Single(authority.Reserves));
    }

    [Fact]
    public async Task CircuitOpenReply_StaysUnknownWithSameIdentity_AndRetryNeverMintsANewReservation()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        // Exactly the reply HttpDriverReservationAuthority returns while its
        // breaker is open: fail fast, no HTTP effect, no identity change.
        authority.ReserveHook = (_, _) => Task.FromResult<ReservationReserveReply>(
            new ReservationReserveReply.DependencyUnavailable("degraded:driver-authority-circuit-open"));

        var start = await Service(authority).StartAsync(id.TripId, 7, 0);

        Assert.Equal(AttemptExecutionKind.DependencyUnavailable, start.Kind);
        var unknown = await AttemptAsync(id);
        Assert.Equal("UNKNOWN", unknown.Status);
        Assert.Equal(id.ReservationId, unknown.ReservationId);
        Assert.Equal("AVAILABLE", (await DriverAsync(id)).Status);
        await using (var driver = new DriverDbContext(fixture.DriverOptions))
            Assert.Empty(await driver.ReservationHistory.Where(h => h.TripId == id.TripId).ToListAsync());

        // Recovery uses the SAME logical operation identity; the real Driver
        // authority is now reachable and commits exactly that reservation.
        authority.ReserveHook = null;
        var reconciled = await Service(authority).ReconcileAsync(id.TripId, 7, 0, retryNotObserved: true);

        Assert.Equal(AttemptExecutionKind.Reserved, reconciled.Kind);
        Assert.Equal(2, authority.Reserves.Count);
        Assert.All(authority.Reserves, sent => Assert.Equal(id, sent));
        var reserved = await AttemptAsync(id);
        Assert.Equal("RESERVED", reserved.Status);
        Assert.Equal(id.ReservationId, reserved.ReservationId);
        var driverRow = await DriverAsync(id);
        Assert.Equal("RESERVED", driverRow.Status);
        Assert.Equal(id.ReservationId, driverRow.ReservationId);
        await using var history = new DriverDbContext(fixture.DriverOptions);
        var rows = await history.ReservationHistory.AsNoTracking().Where(h => h.TripId == id.TripId).ToListAsync();
        Assert.Equal(id.ReservationId, Assert.Single(rows).ReservationId);
    }

    [Theory]
    [InlineData(CandidateStartVerdict.NotPermitted)]
    [InlineData(CandidateStartVerdict.Unknown)]
    public async Task GateDeniesBeforeClaimOrRemoteEffect(CandidateStartVerdict verdict)
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        var service = Service(authority, new TestCandidateStartGate { Verdict = verdict });
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await service.StartAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("READY", (await AttemptAsync(id)).Status);
        Assert.Empty(authority.Reserves);
        Assert.Empty(authority.Queries);
    }

    [Fact]
    public async Task CancellationDeniesNewCandidate_ButExistingOwnershipStillReconciles()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        var gate = new TestCandidateStartGate { Verdict = CandidateStartVerdict.NotPermitted };
        var service = Service(authority, gate);
        // Even an optional retry cannot create a reservation after permission loss.
        Assert.Equal(AttemptExecutionKind.Unresolved, (await service.ReconcileAsync(id.TripId, 7, 0, true)).Kind);
        Assert.Empty(authority.Reserves);
        await authority.ReserveRealAsync(id); // already-dispatched command commits late
        Assert.Equal(AttemptExecutionKind.Reserved, (await service.ReconcileAsync(id.TripId, 7, 0, true)).Kind);
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await service.StartAsync(id.TripId, 7, 1)).Kind);
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Empty(authority.Reserves);
        // No Trip mutation or cleanup execution is claimed by this test.
    }

    [Fact]
    public async Task ConcurrentReconcilers_ConvergeUnderRoundLock()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        await authority.ReserveRealAsync(id);
        var both = Signal();
        var release = Signal();
        var arrived = 0;
        authority.QueryHook = async (sent, ct) =>
        {
            var reply = await authority.QueryRealAsync(sent, ct);
            if (Interlocked.Increment(ref arrived) == 2) both.SetResult();
            await release.Task.WaitAsync(ct);
            return reply;
        };
        var first = Service(authority).ReconcileAsync(id.TripId, 7, 0);
        var second = Service(authority).ReconcileAsync(id.TripId, 7, 0);
        try { await both.Task.WaitAsync(TimeSpan.FromSeconds(4)); }
        finally { release.TrySetResult(); }
        Assert.All(await Task.WhenAll(first, second), result => Assert.Equal(AttemptExecutionKind.Reserved, result.Kind));
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Equal(4, (await DriverAsync(id)).Version);
        Assert.Empty(authority.Reserves);
        Assert.Equal(2, authority.Queries.Count);
    }

    [Fact]
    public async Task ConcurrentNotObservedReconcilersRetrySameIdentityWithOneDriverEffect()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var both = Signal();
        var count = 0;
        var authority = Authority();
        authority.QueryHook = async (sent, ct) =>
        {
            var reply = await authority.QueryRealAsync(sent, ct);
            Assert.IsType<ReservationQueryReply.NotObserved>(reply);
            if (Interlocked.Increment(ref count) == 2) both.TrySetResult();
            await both.Task.WaitAsync(ct);
            return reply;
        };
        var bothAdmitted = Signal();
        var admitted = 0;
        authority.ReserveHook = async (sent, ct) =>
        {
            // Both workers have finished local admission before either Driver
            // effect/finalization, so this proves two exact retries deterministically.
            if (Interlocked.Increment(ref admitted) == 2) bothAdmitted.TrySetResult();
            await bothAdmitted.Task.WaitAsync(ct);
            return await authority.ReserveRealAsync(sent, ct);
        };
        var results = await Task.WhenAll(Service(authority).ReconcileAsync(id.TripId, 7, 0, true),
            Service(authority).ReconcileAsync(id.TripId, 7, 0, true));
        Assert.All(results, result => Assert.Equal(AttemptExecutionKind.Reserved, result.Kind));
        Assert.Equal(2, authority.Queries.Count);
        Assert.Equal(2, authority.Reserves.Count);
        Assert.All(authority.Reserves, sent => Assert.Equal(id, sent));
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await DriverAsync(id)).ReservationId);
        Assert.Equal(4, (await DriverAsync(id)).Version);
        await using var db = new DriverDbContext(fixture.DriverOptions);
        Assert.Single(await db.ReservationHistory.Where(h => h.TripId == id.TripId).ToListAsync());
    }

    [Fact]
    public async Task GoOfflineVersusExecution_UsesDriverPostgresRowArbitration()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        await using var holder = new DriverDbContext(fixture.DriverOptions);
        await using var tx = await holder.Database.BeginTransactionAsync();
        await holder.Database.ExecuteSqlInterpolatedAsync($"SELECT driver_id FROM drivers WHERE driver_id = {id.DriverId} FOR UPDATE");
        var start = Service(authority).StartAsync(id.TripId, 7, 0);
        var offline = new GoOfflineService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection())
            .GoOfflineAsync(new(id.DriverId, 3));
        // Observe actual PostgreSQL waiters, not thread timing or arbitrary sleeps.
        using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(4));
        await using var probe = new NpgsqlConnection(fixture.DriverOptions.Extensions
            .OfType<Microsoft.EntityFrameworkCore.Infrastructure.RelationalOptionsExtension>().Single().ConnectionString);
        await probe.OpenAsync(bounded.Token);
        try
        {
            while (true)
            {
                await using var cmd = new NpgsqlCommand("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND cardinality(pg_blocking_pids(pid)) > 0", probe);
                if ((long)(await cmd.ExecuteScalarAsync(bounded.Token))! >= 2) break;
                await Task.Yield();
            }
        }
        finally { await tx.CommitAsync(); }
        var result = await start;
        var wentOffline = await offline;
        var row = await DriverAsync(id);
        Assert.Equal(4, row.Version);
        if (row.Status == "RESERVED")
        {
            Assert.Equal(AttemptExecutionKind.Reserved, result.Kind);
            Assert.IsType<GoOfflineOutcome.NotAvailable>(wentOffline);
            Assert.Equal(id.ReservationId, row.ReservationId);
        }
        else
        {
            Assert.Equal("OFFLINE", row.Status);
            // The authority now commits a permanent never-reserved decision;
            // ordinary conflict can conclude without treating absence as proof.
            Assert.Equal(AttemptExecutionKind.Rejected, result.Kind);
            Assert.IsType<GoOfflineOutcome.WentOffline>(wentOffline);
            Assert.Equal("REJECTED", (await AttemptAsync(id)).Status);
        }
    }

    [Fact]
    public async Task RepeatedInvocations_PreserveExactIdentityAndBoundCounts()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        for (var i = 0; i < 3; i++)
            Assert.Equal(AttemptExecutionKind.Unresolved, (await Service(authority).ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal(3, authority.Queries.Count);
        Assert.All(authority.Queries, sent => Assert.Equal(id, sent));
        Assert.Empty(authority.Reserves);
        Assert.Equal(id.ReservationId, (await AttemptAsync(id)).ReservationId);
        Assert.Equal(3, (await DriverAsync(id)).Version);
    }

    [Fact]
    public async Task CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles()
    {
        var ids = await fixture.SeedAsync();
        var id = ids[0];
        var authority = Authority();
        var lost = false;
        authority.ReserveHook = async (sent, ct) =>
        {
            Assert.Equal(id, sent);
            var persisted = await AttemptAsync(id);
            Assert.Equal("IN_FLIGHT", persisted.Status);
            Assert.Equal(id.ReservationId, persisted.ReservationId);
            Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(sent, ct));
            Assert.Equal(id.ReservationId, (await DriverAsync(id)).ReservationId);
            lost = true;
            throw new TimeoutException("test-only response suppressed after durable Driver commit");
        };
        var service = Service(authority);
        Assert.Equal(AttemptExecutionKind.Unresolved, (await service.StartAsync(id.TripId, 7, 0)).Kind);
        Assert.True(lost);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal(AttemptExecutionKind.LocalState, (await service.StartAsync(id.TripId, 7, 1)).Kind);
        Assert.Equal("READY", (await AttemptAsync(ids[1])).Status);
        Assert.Equal("AVAILABLE", (await DriverAsync(ids[1])).Status);
        Assert.Equal(AttemptExecutionKind.Reserved, (await Service(authority).ReconcileAsync(id.TripId, 7, 0, true)).Kind);
        Assert.Equal(id, Assert.Single(authority.Queries));
        Assert.Equal(id, Assert.Single(authority.Reserves));
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        Assert.Single(await driver.ReservationHistory.Where(h => h.TripId == id.TripId).ToListAsync());
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(ids.Select(x => x.ReservationId), await matching.MatchingAttempts.Where(a => a.TripId == id.TripId).OrderBy(a => a.Ordinal).Select(a => a.ReservationId).ToListAsync());
    }

    [Fact]
    public async Task StalledAuthority_DoesNotHoldMatchingTransactionConnectionOrRoundLock()
    {
        var id = (await fixture.SeedAsync())[0];
        var other = (await fixture.SeedAsync())[0];
        var entered = Signal();
        var resume = Signal();
        var authority = Authority();
        authority.ReserveHook = async (sent, ct) =>
        {
            entered.SetResult();
            await resume.Task.WaitAsync(ct);
            return await authority.ReserveRealAsync(sent, ct);
        };
        var running = Service(authority).StartAsync(id.TripId, 7, 0);
        try
        {
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(4));
            using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(3));
            // Same round's lock is obtainable, stronger than only independent rounds.
            Assert.IsType<MatchingAttemptClaimOutcome.BlockedByActiveAttempt>(await Claims.TryClaimAsync(id.TripId, 7, 1, bounded.Token));
            Assert.IsType<MatchingAttemptClaimOutcome.Claimed>(await Claims.TryClaimAsync(other.TripId, 7, 0, bounded.Token));
            await using var db = new MatchingDbContext(fixture.MatchingOptions);
            await db.Database.OpenConnectionAsync(bounded.Token);
            await using var cmd = db.Database.GetDbConnection().CreateCommand();
            cmd.CommandText = "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND state = 'idle in transaction'";
            Assert.Equal(0L, (long)(await cmd.ExecuteScalarAsync(bounded.Token))!);
        }
        finally { resume.TrySetResult(); }
        Assert.Equal(AttemptExecutionKind.Reserved, (await running).Kind);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task OldNotObserved_ThenOriginalCommitsAndAdvances_NegativeRetryCannotEraseHistory(bool release)
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        authority.QueryHook = async (sent, ct) =>
        {
            var oldSnapshot = await authority.QueryRealAsync(sent, ct);
            Assert.IsType<ReservationQueryReply.NotObserved>(oldSnapshot);
            Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(sent, ct));
            if (release)
            {
                var releaser = new ReleaseDriverService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
                Assert.IsType<ReleaseDriverOutcome.Released>(await releaser.ReleaseAsync(new(sent.DriverId, sent.TripId, sent.ReservationId), ct));
            }
            else
            {
                // W7 has no StartDriverTrip application primitive: fixture models the
                // subsequent legal lifecycle transition while preserving R/T/history.
                await using var db = new DriverDbContext(fixture.DriverOptions);
                await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE drivers SET status = 'ON_TRIP', version = version + 1 WHERE driver_id = {sent.DriverId}", ct);
            }
            return oldSnapshot;
        };
        var service = Service(authority);
        var result = await service.ReconcileAsync(id.TripId, 7, 0, true);
        Assert.Equal(AttemptExecutionKind.Unresolved, result.Kind);
        Assert.Contains(release ? "version-conflict" : "not-available:ON_TRIP", result.Reason);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await AttemptAsync(id)).ReservationId);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(await Claims.TryClaimAsync(id.TripId, 7, 1));
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var history = await driver.ReservationHistory.SingleAsync(h => h.ReservationId == id.ReservationId);
        Assert.Equal(id.DriverId, history.DriverId);
        Assert.Equal(id.TripId, history.TripId);
        Assert.Equal(release, history.ReleasedAt is not null);
        authority.QueryHook = null;
        Assert.Equal(release ? AttemptExecutionKind.Rejected : AttemptExecutionKind.Reserved,
            (await service.ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Single(authority.Reserves);
        Assert.Equal(2, authority.Queries.Count);
    }

    [Fact]
    public async Task OldRemoteSuccess_CannotOverwriteNewerDurableRejection()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var authority = Authority();
        await authority.ReserveRealAsync(id);
        var observed = Signal();
        var resume = Signal();
        authority.QueryHook = async (sent, ct) =>
        {
            var reply = await authority.QueryRealAsync(sent, ct);
            Assert.IsType<ReservationQueryReply.CurrentlyOwned>(reply);
            observed.SetResult();
            await resume.Task.WaitAsync(ct);
            return reply;
        };
        var slow = Service(authority).ReconcileAsync(id.TripId, 7, 0);
        try
        {
            await observed.Task.WaitAsync(TimeSpan.FromSeconds(4));
            var releaser = new ReleaseDriverService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
            await releaser.ReleaseAsync(new(id.DriverId, id.TripId, id.ReservationId));
            Assert.Equal(AttemptExecutionKind.Rejected, (await Service(Authority()).ReconcileAsync(id.TripId, 7, 0)).Kind);
        }
        finally { resume.TrySetResult(); }
        var stale = await slow;
        Assert.Equal(AttemptExecutionKind.StaleObservation, stale.Kind);
        Assert.Equal("REJECTED", stale.DurableStatus);
        Assert.Equal("REJECTED", (await AttemptAsync(id)).Status);
        Assert.Equal("AVAILABLE", (await DriverAsync(id)).Status);
    }

    [Fact]
    public async Task ProductionDependenciesFailClosed_RegardlessOfDriverUrl()
    {
        var id = (await fixture.SeedAsync())[0];
        var disabled = new UnavailableDriverReservationAuthority();
        var gate = new UnavailableCandidateStartGate();
        Assert.Equal(CandidateStartVerdict.NotPermitted, await gate.CheckAsync(id.TripId, 7, default));
        Assert.IsType<ReservationQueryReply.DependencyUnavailable>(await disabled.QueryAsync(id, default));
        Assert.IsType<ReservationReserveReply.DependencyUnavailable>(await disabled.ReserveAsync(id, default));
        var service = Service(disabled, gate);
        Assert.Equal(AttemptExecutionKind.NotPermitted, (await service.StartAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("READY", (await AttemptAsync(id)).Status);
        await UnknownAsync(id);
        Assert.Equal(AttemptExecutionKind.DependencyUnavailable, (await service.ReconcileAsync(id.TripId, 7, 0, true)).Kind);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal("AVAILABLE", (await DriverAsync(id)).Status);
    }

    [Fact]
    public async Task CallerCancellationAfterCommit_PropagatesAndPreservesUncertainty()
    {
        var id = (await fixture.SeedAsync())[0];
        using var caller = new CancellationTokenSource();
        var authority = Authority();
        authority.ReserveHook = async (sent, ct) =>
        {
            await authority.ReserveRealAsync(sent, ct);
            caller.Cancel();
            ct.ThrowIfCancellationRequested();
            throw new InvalidOperationException("unreachable");
        };
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Service(authority).StartAsync(id.TripId, 7, 0, caller.Token));
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await DriverAsync(id)).ReservationId);
        Assert.Equal(AttemptExecutionKind.Reserved, (await Service(authority).ReconcileAsync(id.TripId, 7, 0)).Kind);
    }

    [Fact]
    public async Task SuccessWithWrongBindingOrSourceVersion_FailsClosed()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        authority.ReserveHook = (sent, _) => Task.FromResult<ReservationReserveReply>(
            new ReservationReserveReply.Reserved(sent.DriverId, Guid.NewGuid(), sent.ReservationId, 4));
        Assert.Equal(AttemptExecutionKind.InvariantError, (await Service(authority).StartAsync(id.TripId, 7, 0)).Kind);
        authority.QueryHook = (sent, _) => Task.FromResult<ReservationQueryReply>(
            new ReservationQueryReply.CurrentlyOwned(sent.DriverId, sent.TripId, sent.ReservationId, sent.ObservedDriverVersion));
        Assert.Equal(AttemptExecutionKind.InvariantError, (await Service(authority).ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal("AVAILABLE", (await DriverAsync(id)).Status);
    }

    [Fact]
    public async Task MatchingCommitAcknowledgementLost_DoesNotClaimRollback_InspectionFindsDurableWinner()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        var options = new DbContextOptionsBuilder<MatchingDbContext>(fixture.MatchingOptions)
            .AddInterceptors(new LostCommitAcknowledgement()).Options;
        var service = new MatchingReservationExecutionService(options, Claims, authority, new TestCandidateStartGate(), TimeProvider.System);
        var result = await service.StartAsync(id.TripId, 7, 0);
        Assert.Equal(AttemptExecutionKind.DependencyUnavailable, result.Kind);
        Assert.Equal("matching-db:commit-unconfirmed-inspect-same-attempt", result.Reason);
        Assert.Null(result.DurableStatus);
        Assert.Equal("RESERVED", (await AttemptAsync(id)).Status);
        Assert.Equal(id.ReservationId, (await DriverAsync(id)).ReservationId);
        Assert.Equal(AttemptExecutionKind.LocalState, (await Service(authority).ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Single(authority.Reserves);
    }

    private sealed class LostCommitAcknowledgement : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(System.Data.Common.DbTransaction transaction,
            TransactionEndEventData eventData, CancellationToken cancellationToken = default) =>
            Task.FromException(new PostgresException("test-only lost commit acknowledgement", "FATAL", "FATAL", PostgresErrorCodes.ConnectionFailure));
    }

    [Fact]
    public async Task DriverDatabaseUnavailable_RealServiceReplyLeavesExistingAttemptUnknown()
    {
        var id = (await fixture.SeedAsync())[0];
        await UnknownAsync(id);
        var options = new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql("Host=127.0.0.1;Port=1;Database=driver_db;Username=test-only;Timeout=1;Pooling=false").Options;
        var authority = new ReservationAuthorityAdapter(options);
        var result = await Service(authority).ReconcileAsync(id.TripId, 7, 0, true);
        Assert.Equal(AttemptExecutionKind.DependencyUnavailable, result.Kind);
        Assert.Equal("degraded:driver-db-unavailable", result.Reason);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        Assert.Equal(id, Assert.Single(authority.Queries));
        Assert.Empty(authority.Reserves);
    }

    [Fact]
    public async Task OtherOwnerSnapshotRemainsUnresolved_UntilDurableRejectionExists()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        var foreign = id with { TripId = Guid.NewGuid(), ReservationId = Guid.NewGuid() };
        await authority.ReserveRealAsync(foreign);
        await UnknownAsync(id);
        var service = Service(authority);
        var observation = await service.ReconcileAsync(id.TripId, 7, 0, true);
        Assert.Equal(AttemptExecutionKind.Unresolved, observation.Kind);
        Assert.Equal("currently-owned-by-other:historical-fence-required", observation.Reason);
        Assert.Equal("UNKNOWN", (await AttemptAsync(id)).Status);
        // A delayed original request now obtains permanent exact negative
        // evidence; the prior other-owner snapshot alone did not permit this.
        Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(await authority.ReserveRealAsync(id));
        Assert.Equal(AttemptExecutionKind.Rejected, (await service.ReconcileAsync(id.TripId, 7, 0)).Kind);
        Assert.Equal("REJECTED", (await AttemptAsync(id)).Status);
        Assert.Equal(foreign.ReservationId, (await DriverAsync(id)).ReservationId);
        Assert.Empty(authority.Reserves);
        Assert.Equal(2, authority.Queries.Count);
    }
}
