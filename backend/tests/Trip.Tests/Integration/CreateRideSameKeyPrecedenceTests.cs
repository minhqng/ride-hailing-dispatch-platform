using System.Collections.Concurrent;
using System.Data.Common;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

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
