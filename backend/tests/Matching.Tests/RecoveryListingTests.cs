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
        var clock = new ManualTimeProvider(MatchingTestBuilders.T0);
        var discovery = StubDiscoverySource.Fixed(MatchingTestBuilders.Discovered(candidates:
            [MatchingTestBuilders.Raw("recovery-one", 100), MatchingTestBuilders.Raw("recovery-two", 200)]));
        var service = new MatchingRoundService(Options, discovery, MatchingTestBuilders.Policy(), clock);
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
        var application = "recovery-cancel-" + Guid.NewGuid().ToString("N");
        var options = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(postgres.ConnectionString + ";Application Name=" + application)
            .AddInterceptors(connections).Options;
        var service = new MatchingAttemptClaimService(options, TimeProvider.System);
        using var canceled = new CancellationTokenSource();
        await using var holder = new MatchingDbContext(Options);
        await using var transaction = await holder.Database.BeginTransactionAsync();
        await holder.Database.ExecuteSqlRawAsync("LOCK TABLE matching_attempts IN ACCESS EXCLUSIVE MODE");
        var read = service.ListRoundAttemptsAsync(Guid.NewGuid(), 0, canceled.Token);
        try
        {
            await using var probe = new Npgsql.NpgsqlConnection(postgres.ConnectionString);
            await probe.OpenAsync();
            using var bounded = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            while (true)
            {
                await using var query = new Npgsql.NpgsqlCommand(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name = $1 AND cardinality(pg_blocking_pids(pid)) > 0", probe);
                query.Parameters.AddWithValue(application);
                if ((long)(await query.ExecuteScalarAsync(bounded.Token))! > 0) break;
                await Task.Yield();
            }
            canceled.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);
        }
        finally
        {
            canceled.Cancel();
            await transaction.RollbackAsync();
        }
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

}
