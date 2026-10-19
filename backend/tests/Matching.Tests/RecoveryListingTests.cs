using Matching.Application;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using System.Data.Common;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class RecoveryListingTests(MatchingPostgresFixture postgres)
{
    private DbContextOptions<MatchingDbContext> Options =>
        new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(postgres.ConnectionString).Options;

    private async Task<Guid> SeedAsync()
    {
        var id = Guid.NewGuid();
        var clock = new ManualTimeProvider(Slice2Builders.T0);
        var discovery = StubDiscoverySource.Fixed(Slice2Builders.Discovered(candidates:
            [Slice2Builders.Raw("recovery-one", 100), Slice2Builders.Raw("recovery-two", 200)]));
        var service = new MatchingRoundService(Options, discovery, Slice2Builders.Policy(), clock);
        Assert.IsType<MatchingRoundOutcome.CanonicalRound>(await service.GetOrCreateAsync(id, 0, 10.762, 106.682));
        return id;
    }

    [Fact]
    public async Task EmptyRoundReturnsMaterializedEmptyResult()
    {
        var service = new MatchingAttemptClaimService(Options, TimeProvider.System);
        Assert.Empty(await service.ListRoundAttemptsAsync(Guid.NewGuid(), 0));
    }

    [Fact]
    public async Task ListingFiltersAndOrdersPersistedAttemptsAfterContextDisposal()
    {
        var id = await SeedAsync();
        await SeedAsync();
        var service = new MatchingAttemptClaimService(Options, TimeProvider.System);
        var rows = await service.ListRoundAttemptsAsync(id, 0);
        Assert.Equal([0, 1], rows.Select(x => x.Ordinal).ToArray());
        Assert.All(rows, x => Assert.Equal(id, x.TripId));
        Assert.Equal(2, rows.Select(x => x.ReservationId).Distinct().Count());
        Assert.Empty(await service.ListRoundAttemptsAsync(id, 1));
        // Enumeration occurs after the method-owned context/reader have disposed.
        Assert.Equal(2, rows.ToArray().Length);
    }

    [Fact]
    public async Task RepeatedAndConcurrentCallsUseIndependentConnectionLifetimes()
    {
        var id = await SeedAsync();
        var service = new MatchingAttemptClaimService(Options, TimeProvider.System);
        for (var i = 0; i < 3; i++) Assert.Equal(2, (await service.ListRoundAttemptsAsync(id, 0)).Count);
        var results = await Task.WhenAll(Enumerable.Range(0, 4).Select(_ => service.ListRoundAttemptsAsync(id, 0)));
        Assert.All(results, rows => Assert.Equal(2, rows.Count));
        await using var check = new MatchingDbContext(Options);
        await using var transaction = await check.Database.BeginTransactionAsync();
        Assert.Equal(2, (await MatchingAttemptClaimService.LoadAttemptsAsync(check, id, 0, CancellationToken.None)).Count);
        await transaction.CommitAsync();
        Assert.Null(check.Database.CurrentTransaction);
        await check.Database.CloseConnectionAsync();
        Assert.Equal(System.Data.ConnectionState.Closed, check.Database.GetDbConnection().State);
    }

    [Fact]
    public async Task CanceledReadDoesNotPoisonSubsequentConnection()
    {
        using var canceled = new CancellationTokenSource();
        canceled.Cancel();
        var service = new MatchingAttemptClaimService(Options, TimeProvider.System);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => service.ListRoundAttemptsAsync(Guid.NewGuid(), 0, canceled.Token));
        Assert.Empty(await service.ListRoundAttemptsAsync(Guid.NewGuid(), 0));
    }

    [Fact]
    public async Task CancellationDuringReadClosesTheOwnedConnection()
    {
        var connections = new ConnectionBalance();
        var command = new BlockListing();
        var options = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(postgres.ConnectionString).AddInterceptors(connections, command).Options;
        var service = new MatchingAttemptClaimService(options, TimeProvider.System);
        using var canceled = new CancellationTokenSource();
        var read = service.ListRoundAttemptsAsync(Guid.NewGuid(), 0, canceled.Token);
        await command.Started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        canceled.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);
        Assert.Equal(1, connections.Opened);
        Assert.Equal(connections.Opened, connections.Closed);
    }

    private sealed class ConnectionBalance : DbConnectionInterceptor
    {
        public int Opened;
        public int Closed;
        public override Task ConnectionOpenedAsync(DbConnection connection, ConnectionEndEventData eventData,
            CancellationToken cancellationToken = default)
        {
            Interlocked.Increment(ref Opened);
            return Task.CompletedTask;
        }
        public override Task ConnectionClosedAsync(DbConnection connection, ConnectionEndEventData eventData)
        {
            Interlocked.Increment(ref Closed);
            return Task.CompletedTask;
        }
    }

    private sealed class BlockListing : DbCommandInterceptor
    {
        public TaskCompletionSource Started { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(DbCommand command,
            CommandEventData eventData, InterceptionResult<DbDataReader> result, CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("FROM matching_attempts", StringComparison.Ordinal))
            {
                Started.TrySetResult();
                await Task.Delay(Timeout.Infinite, cancellationToken);
            }
            return result;
        }
    }
}
