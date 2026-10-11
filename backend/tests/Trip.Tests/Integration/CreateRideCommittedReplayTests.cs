using System.Collections.Concurrent;
using System.Data.Common;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// RHI-006 Ghost Replay repair proofs on real PostgreSQL (Testcontainers,
// postgres:18.6): deterministic transaction-boundary faults through a
// test-only EF Core transaction interceptor. No mocks, no SQLite, no fake
// commit results: the interceptor observes the REAL EF/Npgsql transaction
// lifecycle and throws at one precise phase.
//
//   pre-commit fault   -> NO Replay, rollback proven, same-key retry converges
//   independent routing  -> exception recheck reads outside the failed
//                           transaction (proven with a divergent second DB)
//   post-commit fault  -> durable commit reconciles to canonical Replay
//
// The interceptor is test-only, one-shot per armed phase, and never leaks
// into production registration: production DI is untouched by this file.
[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideCommittedReplayTests
{
    private static readonly DateTime Now = new(2026, 9, 30, 12, 0, 0, DateTimeKind.Utc);

    private readonly TripPostgresFixture _fixture;

    public CreateRideCommittedReplayTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    private DbContextOptions<TripDbContext> CleanOptions() =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_fixture.ConnectionString).Options;

    private DbContextOptions<TripDbContext> FaultOptions(DeterministicTxFaultInterceptor interceptor) =>
        new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString)
            .AddInterceptors(interceptor)
            .Options;

    // The handler's committed reader always targets the same configured
    // database as the request context in these tests (production wiring);
    // the routing test below wires it explicitly to a second database.
    private CreateRideHandler CreateHandler(TripDbContext db) =>
        new(new TripRepository(db), new CommittedRideReader(CleanOptions()));

    private static string Rider(string scope) => $"rider-ghost-{scope}-" + Guid.NewGuid().ToString("N");

    private static string Key(string scope) => $"key-ghost-{scope}-" + Guid.NewGuid().ToString("N");

    // Pre-commit fault (RHI-006 Ghost Replay regression): the failure lands
    // after claim/Trip writes but before PostgreSQL COMMIT succeeds. The
    // handler must return NO Replay and NO fabricated Created; the
    // transaction must roll back (0 durable rows); a later same-key retry
    // must converge to exactly one canonical Trip.
    [Fact]
    public async Task PreCommitFault_ReturnsNoReplayAndRollsBack_RetryConverges()
    {
        var rider = Rider("pre");
        var key = Key("pre");

        await using (var init = new TripDbContext(CleanOptions()))
        {
            await init.Database.MigrateAsync();
        }

        CreateRideResult faulted;
        var commitLog = new ConcurrentQueue<string>();
        var faultOptions = FaultOptions(new DeterministicTxFaultInterceptor(
            new InvalidOperationException("test-only pre-commit fault"),
            failCommitting: true,
            failCommitted: false,
            failRollingBack: false,
            commitLog));
        await using (var db = new TripDbContext(faultOptions))
        {
            faulted = await CreateHandler(db).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        }

        // The fault must have fired at commit time (never after): otherwise
        // this test would pass vacuously without exercising the boundary.
        Assert.Contains(commitLog, phase => phase.StartsWith("Committing", StringComparison.Ordinal));
        Assert.DoesNotContain(commitLog, phase => phase.StartsWith("Committed", StringComparison.Ordinal));

        Assert.Equal(CreateRideStatus.InfrastructureFailure, faulted.Status);

        await using (var verify = new TripDbContext(CleanOptions()))
        {
            Assert.Equal(0, await verify.Trips.CountAsync(r => r.RiderId == rider));
            Assert.Equal(
                0,
                await verify.RideCreateKeys.CountAsync(
                    r => r.RiderId == rider && r.IdempotencyKey == key));
        }

        await using (var retryDb = new TripDbContext(CleanOptions()))
        {
            var retry = await CreateHandler(retryDb).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
            Assert.Equal(CreateRideStatus.Created, retry.Status);
            Assert.NotNull(retry.Trip);

            retryDb.ChangeTracker.Clear();
            Assert.Equal(1, await retryDb.Trips.CountAsync(r => r.RiderId == rider));
            var claim = await retryDb.RideCreateKeys.SingleAsync(
                r => r.RiderId == rider && r.IdempotencyKey == key);
            Assert.Equal(retry.Trip.TripId, claim.TripId);

            var again = await CreateHandler(retryDb).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now.AddMinutes(1));
            Assert.Equal(CreateRideStatus.Replay, again.Status);
            Assert.NotNull(again.Trip);
            Assert.Equal(retry.Trip.TripId, again.Trip.TripId);
        }
    }

    // Structural routing proof (RHI-006 §7): the exception-path recheck must
    // read from an INDEPENDENT context outside the failed transaction — never
    // from the failed DbContext. This test makes the two disagree durably:
    // the handler's own database (A) has nothing committed for the key (a
    // pre-commit fault rolls everything back), while a SECOND real database
    // (B) on the same PostgreSQL server holds a committed same-key claim with
    // a conflicting fingerprint. The handler's context is faulted against A;
    // its committed reader is wired to B. Only a recheck routed through the
    // independent reader can observe B: the expected outcome is
    // IdempotencyConflict pointing at B's canonical TripId. A recheck through
    // the failed context (the repaired defect class) would observe A's
    // rolled-back emptiness and return InfrastructureFailure instead, so this
    // test fails if exception reconciliation ever reuses the failed context.
    [Fact]
    public async Task ExceptionRecheck_UsesIndependentContext_NotFailedTransaction()
    {
        var rider = Rider("route");
        var key = Key("route");
        var realFingerprint = CreateRideFingerprint.Compute(10.772, 106.698, 10.818, 106.652);
        var otherFingerprint = (realFingerprint[0] == 'a' ? "b" : "a") + realFingerprint[1..];
        var canonicalFromB = Guid.NewGuid();

        await using (var init = new TripDbContext(CleanOptions()))
        {
            await init.Database.MigrateAsync();
        }

        Assert.Contains("Database=trip_db", _fixture.ConnectionString, StringComparison.Ordinal);
        var maintenanceOptions = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString.Replace("Database=trip_db", "Database=postgres"))
            .Options;
        await using (var admin = new TripDbContext(maintenanceOptions))
        {
            await admin.Database.ExecuteSqlRawAsync("CREATE DATABASE trip_routing_probe");
        }

        var optionsB = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString.Replace("Database=trip_db", "Database=trip_routing_probe"))
            .Options;
        await using (var dbB = new TripDbContext(optionsB))
        {
            await dbB.Database.MigrateAsync();

            // Divergent durable state visible ONLY to the independent reader:
            // same (rider,key) but a conflicting fingerprint pointing at B's
            // canonical TripId. No Trip row is needed: the mismatch
            // short-circuits to Conflict before any Trip read.
            await dbB.Database.ExecuteSqlRawAsync(
                """
                INSERT INTO ride_create_keys (rider_id, idempotency_key, request_fingerprint, trip_id, created_at)
                VALUES ({0}, {1}, {2}, {3}, {4})
                """,
                [rider, key, otherFingerprint, canonicalFromB, Now]);
        }

        var faultOptionsA = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString)
            .AddInterceptors(new DeterministicTxFaultInterceptor(
                new InvalidOperationException("test-only pre-commit fault"),
                failCommitting: true,
                failCommitted: false,
                failRollingBack: false))
            .Options;

        CreateRideResult result;
        await using (var dbA = new TripDbContext(faultOptionsA))
        {
            var handler = new CreateRideHandler(
                new TripRepository(dbA), new CommittedRideReader(optionsB));
            result = await handler.HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        }

        Assert.Equal(CreateRideStatus.IdempotencyConflict, result.Status);
        Assert.Equal(canonicalFromB, result.ConflictingTripId);
    }

    // Post-commit fault (opposite case): PostgreSQL COMMIT succeeds, then the
    // success signal is lost before the application observes it. The committed
    // claim AND Trip are durable, so the handler must reconcile to the
    // canonical Replay with the original TripId; exactly one row each must
    // exist and a further same-key retry must return the same Trip.
    [Fact]
    public async Task PostCommitResponseFault_ReconcilesCanonicalReplay()
    {
        var rider = Rider("post");
        var key = Key("post");

        await using (var init = new TripDbContext(CleanOptions()))
        {
            await init.Database.MigrateAsync();
        }

        CreateRideResult interrupted;
        var commitLog = new ConcurrentQueue<string>();
        var faultOptions = FaultOptions(new DeterministicTxFaultInterceptor(
            new InvalidOperationException("test-only post-commit response fault"),
            failCommitting: false,
            failCommitted: true,
            failRollingBack: false,
            commitLog));
        await using (var db = new TripDbContext(faultOptions))
        {
            interrupted = await CreateHandler(db).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now);
        }

        // The commit itself succeeded; only the post-commit signal was lost.
        Assert.Contains(commitLog, phase => phase.StartsWith("Committed", StringComparison.Ordinal));

        Assert.Equal(CreateRideStatus.Replay, interrupted.Status);
        Assert.NotNull(interrupted.Trip);

        await using (var verify = new TripDbContext(CleanOptions()))
        {
            Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));
            var claim = await verify.RideCreateKeys.SingleAsync(
                r => r.RiderId == rider && r.IdempotencyKey == key);
            Assert.Equal(interrupted.Trip.TripId, claim.TripId);

            var retry = await CreateHandler(verify).HandleAsync(
                rider, key, 10.772, 106.698, 10.818, 106.652, Now.AddMinutes(1));
            Assert.Equal(CreateRideStatus.Replay, retry.Status);
            Assert.NotNull(retry.Trip);
            Assert.Equal(interrupted.Trip.TripId, retry.Trip.TripId);
            Assert.Equal(1, await verify.Trips.CountAsync(r => r.RiderId == rider));
            Assert.Equal(
                1,
                await verify.RideCreateKeys.CountAsync(
                    r => r.RiderId == rider && r.IdempotencyKey == key));
        }
    }

    // Test-only deterministic fault seam on the REAL EF Core transaction
    // lifecycle. Each armed phase fires exactly once (Interlocked one-shot)
    // so same-key retries converge; unarmed phases delegate to base. Every
    // visited phase is recorded in chronological order so tests can prove the
    // fault actually fired (a passing test with no recorded fault would be
    // vacuous). Never registered in production DI; constructed explicitly per
    // faulted test.
    private sealed class DeterministicTxFaultInterceptor(
        Exception fault,
        bool failCommitting,
        bool failCommitted,
        bool failRollingBack,
        System.Collections.Concurrent.ConcurrentQueue<string>? log = null) : DbTransactionInterceptor
    {
        private int _failCommitting = failCommitting ? 1 : 0;
        private int _failCommitted = failCommitted ? 1 : 0;
        private int _failRollingBack = failRollingBack ? 1 : 0;

        public override ValueTask<InterceptionResult> TransactionCommittingAsync(
            DbTransaction transaction,
            TransactionEventData eventData,
            InterceptionResult result,
            CancellationToken cancellationToken = default)
        {
            log?.Enqueue("CommittingAsync");
            if (Interlocked.Exchange(ref _failCommitting, 0) == 1)
            {
                throw fault;
            }

            return base.TransactionCommittingAsync(transaction, eventData, result, cancellationToken);
        }

        public override Task TransactionCommittedAsync(
            DbTransaction transaction,
            TransactionEndEventData eventData,
            CancellationToken cancellationToken = default)
        {
            log?.Enqueue("CommittedAsync");
            if (Interlocked.Exchange(ref _failCommitted, 0) == 1)
            {
                throw fault;
            }

            return base.TransactionCommittedAsync(transaction, eventData, cancellationToken);
        }

        public override ValueTask<InterceptionResult> TransactionRollingBackAsync(
            DbTransaction transaction,
            TransactionEventData eventData,
            InterceptionResult result,
            CancellationToken cancellationToken = default)
        {
            log?.Enqueue("RollingBackAsync");
            if (Interlocked.Exchange(ref _failRollingBack, 0) == 1)
            {
                throw fault;
            }

            return base.TransactionRollingBackAsync(transaction, eventData, result, cancellationToken);
        }

        public override InterceptionResult TransactionCommitting(
            DbTransaction transaction,
            TransactionEventData eventData,
            InterceptionResult result)
        {
            log?.Enqueue("CommittingSync");
            if (Interlocked.Exchange(ref _failCommitting, 0) == 1)
            {
                throw fault;
            }

            return base.TransactionCommitting(transaction, eventData, result);
        }

        public override void TransactionCommitted(
            DbTransaction transaction,
            TransactionEndEventData eventData)
        {
            log?.Enqueue("CommittedSync");
            if (Interlocked.Exchange(ref _failCommitted, 0) == 1)
            {
                throw fault;
            }

            base.TransactionCommitted(transaction, eventData);
        }

        public override InterceptionResult TransactionRollingBack(
            DbTransaction transaction,
            TransactionEventData eventData,
            InterceptionResult result)
        {
            log?.Enqueue("RollingBackSync");
            if (Interlocked.Exchange(ref _failRollingBack, 0) == 1)
            {
                throw fault;
            }

            return base.TransactionRollingBack(transaction, eventData, result);
        }
    }
}
