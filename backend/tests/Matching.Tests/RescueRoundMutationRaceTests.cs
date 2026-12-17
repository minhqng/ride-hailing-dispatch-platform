using System.Data.Common;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;
using RideHailing.Messaging;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class RescueRoundMutationRaceTests(MatchingPostgresFixture pg)
{
    private DbContextOptions<MatchingDbContext> Options(params IInterceptor[] interceptors) =>
        new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(pg.ConnectionString).AddInterceptors(interceptors).Options;

    [Theory]
    [InlineData(false, false)] [InlineData(false, true)]
    [InlineData(true, false)] [InlineData(true, true)]
    public async Task ReplacementAndOldStageOrFailureCommitHaveOneSerializedOrder(bool noDriver, bool replacementFirst)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var ct = deadline.Token;
        var trip = Guid.NewGuid();
        var clock = new ManualTimeProvider(MatchingTestBuilders.T0);
        var options = Options();
        var input = Envelope(trip, 4, 9, Guid.NewGuid());
        Assert.Equal(IntakeKind.Accepted, (await new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, clock).AcceptAsync(input, ct)).Kind);
        var discovery = new StubDiscoverySource(call => call == 1
            ? MatchingTestBuilders.Discovered(null, MatchingTestBuilders.Raw("old-race-driver", 30))
            : MatchingTestBuilders.Discovered(null));
        var stages = new ProgressiveMatchingService(options, discovery, new Permit(), clock);
        Assert.Equal("OPENED", (await stages.OpenStageAsync(trip, 4, 0, ct)).Kind);
        ClaimedAttempt old;
        await using (var db = new MatchingDbContext(options))
        {
            var row = await db.MatchingAttempts.AsNoTracking().SingleAsync(a => a.TripId == trip, ct);
            old = new(trip, 4, 0, row.DriverId, row.ReservationId, row.ObservedDriverVersion);
        }
        var history = new ReleasedAuthority();
        var execution = new MatchingReservationExecutionService(options, new(options, clock), history, new Permit(), clock);
        Assert.Equal(AttemptExecutionKind.Rejected, (await execution.StartAsync(trip, 4, 0, ct)).Kind);
        if (noDriver)
            for (var stage = 1; stage <= 2; stage++) Assert.Equal("OPENED", (await stages.OpenStageAsync(trip, 4, stage, ct)).Kind);
        var revision = (await stages.InspectAsync(trip, 4, ct))!.WorkflowVersion;
        var request = new ReplacementRoundRequest(old, 5, Guid.NewGuid(), 10);
        var permission = new ReplacementRoundPermission(request, new(old, MatchingTestBuilders.T0.UtcDateTime));
        var pause = new MutationPause(replacementFirst);
        var oldStages = new ProgressiveMatchingService(Options(pause), discovery, new Permit(), clock);
        var oldWork = noDriver ? oldStages.CompleteNoDriverAsync(trip, 4, revision, ct) : oldStages.OpenStageAsync(trip, 4, 1, ct);
        Task<IntakeOutcome>? replacementWork = null;
        try
        {
            await pause.Entered.Task.WaitAsync(ct);
            var admission = new AdmissionSignal();
            var intake = new RideRequestedIntakeService(Options(admission), ProgressiveMatchingPolicy.Default, clock,
                new ReplacementAuthority(permission), new RescueCleanupObserver(history));
            replacementWork = intake.AcceptReplacementAsync(Envelope(trip, 5, 10, request.SourceOperationId), request, ct);
            if (replacementFirst)
                Assert.Equal(IntakeKind.Accepted, (await replacementWork).Kind);
            else
            {
                var pid = await admission.Entered.Task.WaitAsync(ct);
                await WaitForAdvisoryWaitAsync(pid, ct);
                Assert.False(replacementWork.IsCompleted);
            }
        }
        finally
        {
            pause.Resume.TrySetResult();
            // Every task started here is joined even when an assertion or barrier
            // deadline fails. Preserve that original failure while unwinding I/O.
            var owned = replacementWork is null ? oldWork : Task.WhenAll(oldWork, replacementWork);
            try { await owned.WaitAsync(TimeSpan.FromSeconds(5)); }
            catch
            {
                deadline.Cancel();
                try { await owned.WaitAsync(TimeSpan.FromSeconds(5)); }
                catch { /* Task errors are observed below unless an earlier assertion already failed. */ }
            }
        }
        var result = await oldWork;
        Assert.NotNull(replacementWork);
        Assert.Equal(IntakeKind.Accepted, (await replacementWork!).Kind);
        Assert.Equal(replacementFirst ? "SUPERSEDED" : noDriver ? "NO_DRIVER" : "OPENED", result.Kind);
        await using var final = new MatchingDbContext(options);
        Assert.Equal(replacementFirst || !noDriver ? 0 : 1,
            await final.MatchingOutbox.CountAsync(o => o.TripId == trip && o.MessageType == "MatchingFailed", ct));
        Assert.Equal(noDriver ? 3 : replacementFirst ? 1 : 2, await final.MatchingStages.CountAsync(s => s.TripId == trip && s.MatchingRound == 4, ct));
        Assert.Single(await final.MatchingInputs.Where(i => i.TripId == trip && i.MatchingRound == 5).ToListAsync(ct));
    }

    private async Task WaitForAdvisoryWaitAsync(int pid, CancellationToken ct)
    {
        await using var conn = new NpgsqlConnection(pg.ConnectionString);
        await conn.OpenAsync(ct);
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            await using var command = new NpgsqlCommand("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE pid = $1 AND wait_event_type = 'Lock' AND wait_event = 'advisory')", conn);
            command.Parameters.AddWithValue(pid);
            if (await command.ExecuteScalarAsync(ct) is true) return;
            await Task.Yield();
        }
    }

    private static MessageEnvelopeV1<RideRequested> Envelope(Guid trip, int round, long version, Guid source) =>
        new(Guid.NewGuid(), "RideRequested", 1, MatchingTestBuilders.T0, "race-correlation", source.ToString("D"), trip.ToString("D"), version, new(trip, round, 10, 106));

    private sealed class MutationPause(bool beforeLock) : DbCommandInterceptor
    {
        internal TaskCompletionSource Entered = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource Resume = new(TaskCreationOptions.RunContinuationsAsynchronously);
        private int used;
        public override async ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(DbCommand command, CommandEventData data,
            InterceptionResult<int> result, CancellationToken ct = default)
        {
            if (beforeLock && command.CommandText.Contains("pg_advisory_xact_lock", StringComparison.Ordinal) && Interlocked.Exchange(ref used, 1) == 0)
            { Entered.TrySetResult(); await Resume.Task.WaitAsync(ct); }
            return result;
        }
        public override async ValueTask<DbDataReader> ReaderExecutedAsync(DbCommand command, CommandExecutedEventData data,
            DbDataReader result, CancellationToken ct = default)
        {
            if (!beforeLock && command.CommandText.Contains("matching_round >", StringComparison.Ordinal) && Interlocked.Exchange(ref used, 1) == 0)
            { Entered.TrySetResult(); await Resume.Task.WaitAsync(ct); }
            return result;
        }
    }

    private sealed class AdmissionSignal : DbCommandInterceptor
    {
        internal TaskCompletionSource<int> Entered = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(DbCommand command, CommandEventData data,
            InterceptionResult<int> result, CancellationToken ct = default)
        {
            if (command.CommandText.Contains("pg_advisory_xact_lock", StringComparison.Ordinal))
                Entered.TrySetResult(((NpgsqlConnection)command.Connection!).ProcessID);
            return ValueTask.FromResult(result);
        }
    }

    private sealed class Permit : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) => Task.FromResult(CandidateStartVerdict.Permitted);
    }
    private sealed class ReplacementAuthority(ReplacementRoundPermission permission) : ITripReplacementAuthority
    {
        public Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct) =>
            Task.FromResult(ReplacementAuthorityCheck.Grant(permission));
    }
    private sealed class ReleasedAuthority : IDriverReservationAuthority
    {
        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt id, CancellationToken ct) => Task.FromResult<ReservationReserveReply>(
            new ReservationReserveReply.DefinitivelyRejected(id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion, "controlled-permanent-negative"));
        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct) => Task.FromResult<ReservationQueryReply>(
            new ReservationQueryReply.HistoricallyReleased(id.DriverId, id.TripId, id.ReservationId, MatchingTestBuilders.T0.UtcDateTime));
    }
}
