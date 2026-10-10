using System.Collections.Concurrent;
using System.Data.Common;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// RHI-006 same-key precedence regression (PR #25 attempt-2 CI evidence):
// backend run 38043590197 attempt 2 reported
// kinds=[ActiveTripConflict,Created] trips=1 claims=1 for two requests with
// identical Rider + Idempotency-Key + payload. The required contract is
// 1 Created + 1 Replay on the same canonical TripId.
//
// Proven source path (CreateRideHandler, checkpoint 04ffeb6): the sequential
// fast path reads the idempotency claim, then reads the visible active Trip.
// A concurrent winner can commit the SAME key between those two reads. The
// loser then observes the winner's Trip via the active check and returns
// ActiveTripConflict without ever re-resolving its own key (RHI-006 must
// take precedence over the RHI-031 active conflict report for the same
// logical operation).
//
// This test forces that exact interleaving deterministically with a
// test-only command gate on the loser's context (no production hook, no
// sleeps): the loser runs its claim read, the winner commits, and only then
// is the loser's active-trip read allowed to execute. Real PostgreSQL
// (Testcontainers, postgres:18.6), real handler, real repository.
[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideSameKeyPrecedenceTests
{
    private static readonly DateTime Now = new(2026, 10, 2, 12, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public CreateRideSameKeyPrecedenceTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    private DbContextOptions<TripDbContext> CleanOptions() =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_fixture.ConnectionString).Options;

    [Fact]
    public async Task SameKey_WinnerCommitsBetweenLoserClaimAndActiveReads_LoserReplays()
    {
        var rider = "rider-precedence-" + Guid.NewGuid().ToString("N");
        var key = "key-precedence-" + Guid.NewGuid().ToString("N");

        await using (var init = new TripDbContext(CleanOptions()))
        {
            await init.Database.MigrateAsync();
        }

        var gate = new ClaimActiveGateInterceptor();
        var loserOptions = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString)
            .AddInterceptors(gate)
            .Options;
        var sharedOptions = CleanOptions();

        // The loser starts first and pauses inside its post-claim reads until
        // the winner has committed. Same logical request on both sides.
        var loserTask = Task.Run(async () =>
        {
            await using var db = new TripDbContext(loserOptions);
            var handler = new CreateRideHandler(
                new TripRepository(db), new CommittedRideReader(sharedOptions));
            return await handler.HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        });

        // The winner only starts after the loser's claim read was observed,
        // so the winner's commit strictly lands between the loser's claim
        // read and its later reads — the CI interleaving under investigation.
        var winnerResult = await Task.Run(async () =>
        {
            var claimSeen = await Task.WhenAny(
                gate.ClaimReadDone, Task.Delay(TimeSpan.FromSeconds(30)));
            Assert.True(
                ReferenceEquals(claimSeen, gate.ClaimReadDone),
                "Gate did not observe the loser claim read; the interleaving was not forced.");

            await using var db = new TripDbContext(sharedOptions);
            var handler = new CreateRideHandler(
                new TripRepository(db), new CommittedRideReader(sharedOptions));
            var result = await handler.HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
            Assert.Equal(CreateRideStatus.Created, result.Status);
            gate.SignalWinnerCommitted();
            return result;
        });

        var loserCompleted = await Task.WhenAny(
            loserTask, Task.Delay(TimeSpan.FromSeconds(60)));
        Assert.True(
            ReferenceEquals(loserCompleted, loserTask),
            "Loser request did not complete; the command gate may have deadlocked.");
        var loserResult = await loserTask;

        // The gate must have engaged in strict order; otherwise this test
        // would pass vacuously without exercising the proven race window.
        var events = gate.Events.ToList();
        var claimIndex = events.IndexOf("ClaimRead");
        var gatedIndex = events.IndexOf("ActiveGated");
        var committedIndex = events.IndexOf("WinnerCommitted");
        var proceedIndex = events.IndexOf("ActiveProceed");
        Assert.True(
            claimIndex >= 0 && gatedIndex >= 0 && committedIndex >= 0 && proceedIndex >= 0,
            $"Gate did not engage fully; observed events=[{string.Join(",", events)}].");
        Assert.True(
            claimIndex < committedIndex && committedIndex < proceedIndex,
            $"Gate order violated; observed events=[{string.Join(",", events)}].");

        // Required same-key contract: the losing request replays the
        // winner's canonical Trip instead of reporting ActiveTripConflict.
        // No identities, keys, or credentials are printed.
        var results = new[] { winnerResult, loserResult };
        var created = results.Count(r => r.Status == CreateRideStatus.Created);
        var replayed = results.Count(r => r.Status == CreateRideStatus.Replay);
        var kinds = string.Join(
            ",", results.Select(r => r.Status.ToString()).OrderBy(s => s));
        Assert.True(
            created == 1 && replayed == 1,
            $"Same-key precedence expected 1 Created + 1 Replay but observed kinds=[{kinds}].");

        var tripIds = results
            .Where(r => r.Trip is not null)
            .Select(r => r.Trip!.TripId)
            .Distinct()
            .ToList();
        Assert.Single(tripIds);

        await using var verify = new TripDbContext(sharedOptions);
        Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));
        Assert.Equal(
            1,
            await verify.RideCreateKeys.CountAsync(
                r => r.RiderId == rider && r.IdempotencyKey == key));
        var claim = await verify.RideCreateKeys.SingleAsync(
            r => r.RiderId == rider && r.IdempotencyKey == key);
        Assert.Equal(tripIds[0], claim.TripId);
    }

    // Test-only read gate (never registered in production DI): observes the
    // loser's claim SELECT, then holds every later loser reader until the
    // winner signals its commit. On the unfixed code the only reader in that
    // window is the active-trip check — the proven race — and holding it
    // forces the CI interleaving. Claim INSERTs and Trip INSERTs travel as
    // non-query commands and are never gated. After the production fix, the
    // loser's same-key recheck readers also fall past the (already signaled)
    // gate and proceed normally.
    private sealed class ClaimActiveGateInterceptor : DbCommandInterceptor
    {
        private readonly TaskCompletionSource _claimReadDone =
            new(TaskCreationOptions.RunContinuationsAsynchronously);
        private readonly TaskCompletionSource _winnerCommitted =
            new(TaskCreationOptions.RunContinuationsAsynchronously);
        private int _claimSignaled;

        public Task ClaimReadDone => _claimReadDone.Task;

        public ConcurrentQueue<string> Events { get; } = new();

        public void SignalWinnerCommitted()
        {
            Events.Enqueue("WinnerCommitted");
            _winnerCommitted.TrySetResult();
        }

        public override ValueTask<DbDataReader> ReaderExecutedAsync(
            DbCommand command,
            CommandExecutedEventData eventData,
            DbDataReader result,
            CancellationToken cancellationToken = default)
        {
            if (Interlocked.CompareExchange(ref _claimSignaled, 1, 0) == 0 &&
                command.CommandText.Contains("ride_create_keys", StringComparison.OrdinalIgnoreCase))
            {
                Events.Enqueue("ClaimRead");
                _claimReadDone.TrySetResult();
            }

            return base.ReaderExecutedAsync(command, eventData, result, cancellationToken);
        }

        public override async ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command,
            CommandEventData eventData,
            InterceptionResult<DbDataReader> result,
            CancellationToken cancellationToken = default)
        {
            // Hold EVERY post-claim loser reader until the winner commits.
            // No IsCompleted shortcut: under parallel-suite CPU contention the
            // winner can commit before the loser thread is rescheduled, and
            // skipping the hold then would let the engagement proof below pass
            // vacuously. Waiting on an already-completed task returns
            // immediately, so both thread orders stay correct and deadlock
            // free (the winner runs on clean options and never enters this
            // gate). On the unfixed code the only reader in this window is
            // the active-trip check — the proven race.
            if (Volatile.Read(ref _claimSignaled) == 1)
            {
                Events.Enqueue("ActiveGated");
                await _winnerCommitted.Task.WaitAsync(
                    TimeSpan.FromSeconds(30), cancellationToken).ConfigureAwait(false);
                Events.Enqueue("ActiveProceed");
            }

            return await base.ReaderExecutingAsync(
                command, eventData, result, cancellationToken).ConfigureAwait(false);
        }
    }
}
