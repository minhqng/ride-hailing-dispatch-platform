using System.Data.Common;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;

namespace Matching.Tests;

// Commit-ambiguity proofs (REPAIR-03, FINDING-04): a dependency failure
// around commit observation or canonical reload returns DependencyUnavailable
// WITHOUT promising zero durable effect, and retry of the SAME logical
// (tripId, matchingRound) converges to the persisted canonical graph.
// Deterministic EF interceptors only (no sleeps, no timing races); real
// PostgreSQL (Testcontainers) is the durable oracle.
[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingRoundCommitRetryTests
{
    private const double PickupLat = 10.7620;
    private const double PickupLon = 106.6820;

    private readonly MatchingPostgresFixture _pg;

    public MatchingRoundCommitRetryTests(MatchingPostgresFixture pg)
    {
        _pg = pg;
    }

    private DbContextOptions<MatchingDbContext> PgOptions(
        string? connectionString = null,
        IInterceptor? extra = null)
    {
        var builder = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(connectionString ?? _pg.ConnectionString);
        if (extra is not null)
            builder.AddInterceptors(extra);
        return builder.Options;
    }

    private static MatchingRoundService Service(
        DbContextOptions<MatchingDbContext> options,
        ICandidateDiscoverySource discovery) => new(
            options,
            discovery,
            Slice2Builders.Policy(),
            new ManualTimeProvider(Slice2Builders.T0));

    private async Task<(int Rounds, int Attempts, List<Guid> ReservationIds)> LoadDbAsync(
        Guid tripId, int round)
    {
        await using var db = new MatchingDbContext(PgOptions());
        var rounds = await db.MatchingRounds.CountAsync(r => r.TripId == tripId && r.MatchingRound == round);
        var ids = await db.MatchingAttempts
            .AsNoTracking()
            .Where(a => a.TripId == tripId && a.MatchingRound == round)
            .OrderBy(a => a.Ordinal)
            .Select(a => a.ReservationId)
            .ToListAsync();
        return (rounds, ids.Count, ids);
    }

    private static MatchingRoundOutcome.CanonicalRound RequireCanonical(MatchingRoundOutcome outcome) =>
        Assert.IsType<MatchingRoundOutcome.CanonicalRound>(outcome);

    [Fact]
    public async Task PostCommitReloadFailure_ReturnsDependencyUnavailable_ThenRetryConverges()
    {
        // Commit succeeds; the post-commit canonical reload observes a
        // synthetic connection loss (08006). First outcome is
        // DependencyUnavailable while (1, 2) is ALREADY durable: the contract
        // promises unknown effect, never zero write.
        var tripId = Guid.NewGuid();
        var firstStub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates:
            [
                Slice2Builders.Raw("W5-R1-D1", 100),
                Slice2Builders.Raw("W5-R1-D2", 200),
            ]));
        var first = Service(
            PgOptions(extra: new FailReadsAfterFirstSaveInterceptor(PostgresErrorCodes.ConnectionFailure)),
            firstStub);

        var outcome = await first.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
        var unavailable = Assert.IsType<MatchingRoundOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:matching-db-unavailable", unavailable.Reason);
        Assert.Equal(1, firstStub.CallCount);

        var durable = await LoadDbAsync(tripId, 0);
        Assert.Equal((1, 2), (durable.Rounds, durable.Attempts));

        // Retry SAME identity with a clean read path: canonical winner, SAME
        // persisted reservationIds, no new rows, zero rediscovery.
        var retryStub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-R1-D9", 50)));
        var retry = RequireCanonical(await Service(PgOptions(), retryStub)
            .GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Equal(durable.ReservationIds, retry.Attempts.Select(a => a.ReservationId).ToArray());
        Assert.Equal(new[] { "W5-R1-D1", "W5-R1-D2" }, retry.Attempts.Select(a => a.DriverId).ToArray());
        Assert.Equal(0, retryStub.CallCount);

        var after = await LoadDbAsync(tripId, 0);
        Assert.Equal((1, 2), (after.Rounds, after.Attempts));
        Assert.Equal(durable.ReservationIds, after.ReservationIds);
    }

    [Fact]
    public async Task CommitBoundaryThrow_LeavesDurableGraph_ThenRetryConverges()
    {
        // The database COMMIT succeeds; the client path then observes a
        // synthetic transport loss (08006, the transaction_resolution_unknown
        // family included in spirit: effect unknown, never definite rollback).
        // First outcome may be DependencyUnavailable while (1, 2) is durable.
        var tripId = Guid.NewGuid();
        var firstStub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates:
            [
                Slice2Builders.Raw("W5-R2-D1", 100),
                Slice2Builders.Raw("W5-R2-D2", 200),
            ]));
        var first = Service(
            PgOptions(extra: new ThrowAfterCommitInterceptor(PostgresErrorCodes.ConnectionFailure)),
            firstStub);

        var outcome = await first.GetOrCreateAsync(tripId, 0, PickupLat, PickupLon);
        var unavailable = Assert.IsType<MatchingRoundOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:matching-db-unavailable", unavailable.Reason);

        // The graph is atomically durable despite the observed failure: never
        // a partial round, never half-written attempts.
        var durable = await LoadDbAsync(tripId, 0);
        Assert.Equal((1, 2), (durable.Rounds, durable.Attempts));

        var retryStub = StubDiscoverySource.Fixed(Slice2Builders.Discovered(
            candidates: Slice2Builders.Raw("W5-R2-D9", 50)));
        var retry = RequireCanonical(await Service(PgOptions(), retryStub)
            .GetOrCreateAsync(tripId, 0, PickupLat, PickupLon));
        Assert.Equal(durable.ReservationIds, retry.Attempts.Select(a => a.ReservationId).ToArray());
        Assert.Equal(new[] { "W5-R2-D1", "W5-R2-D2" }, retry.Attempts.Select(a => a.DriverId).ToArray());
        Assert.Equal(0, retryStub.CallCount);
    }

    /// <summary>
    /// Fails canonical round reload commands only AFTER the first successful
    /// save-changes write: the pre-discovery replay load passes, persistence
    /// commits, and the post-commit canonical reload observes a synthetic
    /// dependency-class failure. The Npgsql provider executes modification
    /// commands on the reader path, so the save marker keys off INSERT
    /// commands (deterministic for this schema). Test-only.
    /// </summary>
    private sealed class FailReadsAfterFirstSaveInterceptor(string sqlState) : DbCommandInterceptor
    {
        private int _saves;

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command,
            CommandEventData eventData,
            InterceptionResult<DbDataReader> result,
            CancellationToken cancellationToken = default)
        {
            if (command.CommandText.TrimStart().StartsWith("INSERT", StringComparison.OrdinalIgnoreCase))
                Interlocked.Increment(ref _saves);
            else if (Volatile.Read(ref _saves) > 0 &&
                command.CommandText.Contains("FROM matching_rounds AS", StringComparison.Ordinal) &&
                !command.CommandText.Contains("SELECT EXISTS", StringComparison.Ordinal))
                throw new PostgresException(
                    "synthetic post-commit read loss", "FATAL", "FATAL", sqlState);
            return base.ReaderExecutingAsync(command, eventData, result, cancellationToken);
        }
    }

    /// <summary>
    /// Throws a synthetic dependency-class failure AFTER the database
    /// transaction already committed (interceptor runs post-commit): the
    /// client observes failure while the graph is durable. Test-only,
    /// deterministic; models CommitAsync response loss.
    /// </summary>
    private sealed class ThrowAfterCommitInterceptor(string sqlState) : DbTransactionInterceptor
    {
        private int _thrown;

        public override Task TransactionCommittedAsync(
            DbTransaction transaction,
            TransactionEndEventData eventData,
            CancellationToken cancellationToken = default)
        {
            if (Interlocked.CompareExchange(ref _thrown, 1, 0) == 0)
                return Task.FromException(new PostgresException(
                    "synthetic post-commit response loss", "FATAL", "FATAL", sqlState));
            return Task.CompletedTask;
        }
    }
}
