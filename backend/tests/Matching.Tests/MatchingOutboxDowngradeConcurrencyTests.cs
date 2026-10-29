using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;

namespace Matching.Tests;

[Collection(MatchingPostgresCollection.Name)]
public sealed class MatchingOutboxDowngradeConcurrencyTests(MatchingPostgresFixture pg, MatchingRedisFixture redis,
    Xunit.Abstractions.ITestOutputHelper output)
    : IClassFixture<MatchingRedisFixture>
{
    private const string Before = "20261020090345_AddProgressiveMatching";
    private const string Current = "20261022020732_AddMatchingOutboxDelivery";
    private const string W11 = "20261024000100_AddRescueAdmission";
    private static readonly string[] LockOrder = ["matching_outbox"];
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);

    private async Task<DbContextOptions<MatchingDbContext>> Database()
    {
        var cs = new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = "matching_down_" + Guid.NewGuid().ToString("N") };
        await using var admin = new NpgsqlConnection(pg.ConnectionString);
        await admin.OpenAsync();
        await using var create = new NpgsqlCommand($"CREATE DATABASE \"{cs.Database}\"", admin);
        await create.ExecuteNonQueryAsync();
        var options = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(cs.ConnectionString).Options;
        await using var db = new MatchingDbContext(options);
        await db.Database.MigrateAsync();
        return options;
    }

    private static string Connection(DbContextOptions<MatchingDbContext> options)
    {
        using var db = new MatchingDbContext(options);
        return db.Database.GetConnectionString()!;
    }

    private static DbContextOptions<MatchingDbContext> Named(DbContextOptions<MatchingDbContext> options,
        string application, Microsoft.EntityFrameworkCore.Diagnostics.IInterceptor? interceptor = null)
    {
        var cs = new NpgsqlConnectionStringBuilder(Connection(options)) { ApplicationName = application };
        var builder = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(cs.ConnectionString);
        if (interceptor is not null) builder.AddInterceptors(interceptor);
        return builder.Options;
    }

    private static async Task Down(DbContextOptions<MatchingDbContext> options)
    {
        await using var db = new MatchingDbContext(options);
        await db.GetService<IMigrator>().MigrateAsync(Before);
    }

    private static async Task DownTo(DbContextOptions<MatchingDbContext> options, string target)
    {
        await using var db = new MatchingDbContext(options);
        await db.GetService<IMigrator>().MigrateAsync(target);
    }

    private MatchingOutboxStore Store(DbContextOptions<MatchingDbContext> options, int budget = 3) =>
        new(options, clock, new(budget, TimeSpan.FromSeconds(10), TimeSpan.FromSeconds(5)));

    private async Task<MatchingOutboxRecord> Seed(DbContextOptions<MatchingDbContext> options)
    {
        await redis.FlushAsync(); var trip = Guid.NewGuid();
        var policy = new ProgressiveMatchingPolicy("downgrade-test", MatchingPolicy.Default,
            MatchingPolicy.Default with { RadiusMeters = MatchingPolicy.Default.RadiusMeters + 1000 },
            MatchingPolicy.Default with { RadiusMeters = MatchingPolicy.Default.RadiusMeters + 2000 });
        Assert.True((await new RideRequestedIntakeService(options, policy, clock).AcceptAsync(
            new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1, Slice2Builders.T0,
                "original-flow", "source-command", trip.ToString("D"), 1, new(trip, 0, 10.7, 106.6)))).AckEligible);
        var service = new ProgressiveMatchingService(options, new CandidateDiscoveryAdapter(redis.Mux), new Permit(), clock);
        for (var i = 0; i < 3; i++) await service.OpenStageAsync(trip, 0, i);
        var ready = (await service.InspectAsync(trip, 0))!;
        Assert.Equal("NO_DRIVER", (await service.CompleteNoDriverAsync(trip, 0, ready.WorkflowVersion)).State!.RoundStatus);
        await using var db = new MatchingDbContext(options);
        // The downgrade contracts predate per-stage progress rows; keep this
        // fixture on the single terminal intent it is designed to guard.
        await db.MatchingOutbox.Where(x => x.MessageType == "MatchingProgressed").ExecuteDeleteAsync();
        return await db.MatchingOutbox.SingleAsync();
    }

    private static async Task<string[]> Catalog(DbContextOptions<MatchingDbContext> options)
    {
        await using var db = new MatchingDbContext(options);
        var rows = await db.Database.SqlQueryRaw<string>("""
            SELECT 'constraint:' || conname || ':' || pg_get_constraintdef(oid) AS "Value"
            FROM pg_constraint WHERE conrelid IN (SELECT oid FROM pg_class WHERE relname LIKE 'matching%')
            UNION ALL SELECT 'index:' || indexdef FROM pg_indexes WHERE tablename LIKE 'matching%'
            UNION ALL SELECT 'trigger:' || pg_get_triggerdef(oid) FROM pg_trigger
                WHERE NOT tgisinternal AND tgrelid IN (SELECT oid FROM pg_class WHERE relname LIKE 'matching%')
            UNION ALL SELECT 'migration:' || "MigrationId" FROM "__EFMigrationsHistory"
            """).ToArrayAsync();
        return rows.Order().ToArray();
    }

    private static async Task<string[]> Business(DbContextOptions<MatchingDbContext> options)
    {
        await using var db = new MatchingDbContext(options);
        var rows = await db.Database.SqlQueryRaw<string>("""
            SELECT 'round:' || to_jsonb(r)::text AS "Value" FROM matching_rounds r
            UNION ALL SELECT 'stage:' || to_jsonb(s)::text FROM matching_stages s
            UNION ALL SELECT 'attempt:' || to_jsonb(a)::text FROM matching_attempts a
            """).ToArrayAsync();
        return rows.Order().ToArray();
    }

    private static async Task CheckRetained(DbContextOptions<MatchingDbContext> options,
        MatchingOutboxRecord original, string state, string[] catalog, string[] business)
    {
        Assert.Equal(catalog, await Catalog(options)); Assert.Equal(business, await Business(options));
        await using var check = new MatchingDbContext(options);
        var row = await check.MatchingOutbox.SingleAsync();
        Assert.Equal(original.MessageId, row.MessageId); Assert.Equal(original.TripId, row.TripId);
        Assert.Equal(original.MatchingRound, row.MatchingRound); Assert.Equal(original.EnvelopeJson, row.EnvelopeJson);
        Assert.Equal(original.CreatedAt, row.CreatedAt); Assert.Equal(state, row.DeliveryState);
        Assert.Equal(1, row.AttemptCount); Assert.Contains(Current, await check.Database.GetAppliedMigrationsAsync());
        Assert.Equal(original.MessageId, (await check.MatchingRounds.SingleAsync()).ResultIdentity);
        Assert.False(check.Database.HasPendingModelChanges());
    }

    [Fact]
    public async Task CommittedClaimCannotLoseItsLeaseOrAttemptToDowngrade()
    {
        var options = await Database(); var original = await Seed(options);
        // Quiesce migrations newer than the delivery guard so the attempted
        // downgrade reaches the W10 boundary this test owns.
        await DownTo(options, Current);
        var catalog = await Catalog(options); var business = await Business(options);
        var pause = new MigrationConcurrencyProbe.PauseWrite();
        var writerOptions = new DbContextOptionsBuilder<MatchingDbContext>(options).AddInterceptors(pause).Options;
        var claim = Store(writerOptions).ClaimAsync("claim-worker", 1);
        var writerPid = await pause.Entered.Task.WaitAsync(MigrationConcurrencyProbe.Timeout);
        var app = "claim-down-" + Guid.NewGuid().ToString("N");
        var guard = new MigrationConcurrencyProbe.GuardProbe("matching_outbox", LockOrder);
        var down = Down(Named(options, app, guard));
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), app, "matching_outbox", writerPid, "AccessExclusiveLock");
            Assert.False(guard.Entered.Task.IsCompleted); Assert.False(down.IsCompleted);
        }
        finally { pause.Resume.TrySetResult(); }
        var lease = Assert.Single(await claim);
        await Assert.ThrowsAsync<PostgresException>(() => down);
        await CheckRetained(options, original, "LEASED", catalog, business);
        await using var check = new MatchingDbContext(options);
        var row = await check.MatchingOutbox.SingleAsync();
        Assert.Equal(lease.LeaseToken, row.LeaseToken); Assert.Equal("claim-worker", row.WorkerId);
        Assert.Equal(lease.LeaseExpiresAt, row.LeaseExpiresAt); Assert.Null(row.ConfirmedAt);
        Assert.False(await Store(options).SettleAsync(row.MessageId, "claim-worker", Guid.NewGuid(), PublishOutcome.Confirmed));
    }

    [Theory]
    [InlineData(PublishOutcome.Confirmed, 3, "SENT")]
    [InlineData(PublishOutcome.Unknown, 3, "RETRY_WAIT")]
    [InlineData(PublishOutcome.Unroutable, 1, "PARKED")]
    public async Task CommittedSettlementCannotLoseDeliveryEvidenceToDowngrade(PublishOutcome outcome, int budget, string state)
    {
        var options = await Database(); var original = await Seed(options);
        await DownTo(options, Current);
        var lease = Assert.Single(await Store(options, budget).ClaimAsync("settle-worker", 1));
        await using var blocker = new NpgsqlConnection(Connection(options)); await blocker.OpenAsync();
        await using (var setup = new NpgsqlCommand("""
            CREATE FUNCTION pause_outbox_settlement() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN PERFORM pg_advisory_xact_lock(771234); RETURN NEW; END $$;
            CREATE TRIGGER pause_outbox_settlement AFTER UPDATE ON matching_outbox
            FOR EACH ROW WHEN (NEW."DeliveryState" <> 'LEASED') EXECUTE FUNCTION pause_outbox_settlement();
            SELECT pg_advisory_lock(771234);
            """, blocker)) await setup.ExecuteNonQueryAsync();
        var catalog = await Catalog(options); var business = await Business(options);
        var writerApp = "settlement-" + Guid.NewGuid().ToString("N");
        var settlement = Store(Named(options, writerApp), budget).SettleAsync(lease.MessageId,
            "settle-worker", lease.LeaseToken!.Value, outcome, "controlled-outcome");
        int writerPid;
        // The AFTER UPDATE trigger gates the real store SQL before its implicit commit.
        using (var deadline = new CancellationTokenSource(MigrationConcurrencyProbe.Timeout))
        {
            while (true)
            {
                await using var query = new NpgsqlCommand("SELECT pid FROM pg_stat_activity WHERE application_name = $1 AND $2 = ANY(pg_blocking_pids(pid))", blocker);
                query.Parameters.AddWithValue(writerApp); query.Parameters.AddWithValue(blocker.ProcessID);
                var value = await query.ExecuteScalarAsync(deadline.Token);
                if (value is int pid) { writerPid = pid; break; }
                await Task.Yield();
            }
        }
        var app = "settle-down-" + Guid.NewGuid().ToString("N");
        var guard = new MigrationConcurrencyProbe.GuardProbe("matching_outbox", LockOrder);
        var down = Down(Named(options, app, guard));
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), app, "matching_outbox", writerPid, "AccessExclusiveLock");
            Assert.False(guard.Entered.Task.IsCompleted);
        }
        finally
        {
            await using var release = new NpgsqlCommand("SELECT pg_advisory_unlock(771234)", blocker);
            Assert.True((bool)(await release.ExecuteScalarAsync())!);
        }
        Assert.True(await settlement);
        await Assert.ThrowsAsync<PostgresException>(() => down);
        await CheckRetained(options, original, state, catalog, business);
        await using var check = new MatchingDbContext(options);
        var row = await check.MatchingOutbox.SingleAsync();
        Assert.Null(row.LeaseToken); Assert.Null(row.WorkerId); Assert.Null(row.LeaseExpiresAt);
        Assert.Equal(outcome.ToString(), row.LastOutcome); Assert.Equal("controlled-outcome", row.LastErrorCode);
        Assert.Equal(outcome == PublishOutcome.Confirmed, row.ConfirmedAt is not null);
        Assert.Equal(state == "RETRY_WAIT", row.NextAttemptAt is not null);
    }

    [Fact]
    public async Task DowngradeFirstRejectsBlockedClaimAndStaleSettlementWithoutResettingAnAttempt()
    {
        var options = await Database(); var original = await Seed(options);
        var catalog = await Catalog(options); var business = await Business(options);
        // EF commits each migration separately. The documented rollback runbook
        // quiesces writers and downs W11 first; only then does the retained W10
        // guard race run with no inter-migration writer window.
        var w11Gate = new MigrationConcurrencyProbe.GuardProbe("matching_outbox", LockOrder);
        await DownTo(Named(options, "w11-quiesced-down", w11Gate), Current);
        Assert.Single(w11Gate.ValidatedGuardTransactionIds);
        await using (var w11Check = new MatchingDbContext(options))
        {
            Assert.DoesNotContain(W11, await w11Check.Database.GetAppliedMigrationsAsync());
            Assert.Contains(Current, await w11Check.Database.GetAppliedMigrationsAsync());
        }
        var gate = new MigrationConcurrencyProbe.GuardProbe("matching_outbox", LockOrder, pause: true);
        var down = Down(Named(options, "migration-first", gate));
        var downPid = await gate.Entered.Task.WaitAsync(MigrationConcurrencyProbe.Timeout);
        var claimApp = "blocked-claim-" + Guid.NewGuid().ToString("N");
        var settleApp = "blocked-settle-" + Guid.NewGuid().ToString("N");
        var claim = Store(Named(options, claimApp)).ClaimAsync("late-worker", 1);
        // No valid lease exists on PENDING/0; this deliberately tests a stale settlement.
        var settlement = Store(Named(options, settleApp)).SettleAsync(original.MessageId, "stale-worker", Guid.NewGuid(), PublishOutcome.Confirmed);
        try
        {
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), claimApp, "matching_outbox", downPid, "RowShareLock");
            await MigrationConcurrencyProbe.WaitForBlockedAsync(Connection(options), settleApp, "matching_outbox", downPid, "RowExclusiveLock");
            Assert.False(claim.IsCompleted); Assert.False(settlement.IsCompleted);
        }
        finally { gate.Resume.TrySetResult(); }
        await down;
        output.WriteLine("Validated W11/W10 downgrade guard PostgreSQL transaction IDs: " +
            string.Join(", ", w11Gate.ValidatedGuardTransactionIds.Concat(gate.ValidatedGuardTransactionIds)));
        Assert.Single(gate.ValidatedGuardTransactionIds);
        Assert.NotNull(await Record.ExceptionAsync(() => claim));
        Assert.NotNull(await Record.ExceptionAsync(() => settlement));
        await using var check = new MatchingDbContext(options);
        Assert.DoesNotContain(Current, await check.Database.GetAppliedMigrationsAsync());
        Assert.Equal(business, await Business(options));
        var legacy = await check.Database.SqlQueryRaw<Guid>("SELECT \"MessageId\" AS \"Value\" FROM matching_outbox").SingleAsync();
        Assert.Equal(original.MessageId, legacy);
        await check.Database.MigrateAsync();
        var row = await check.MatchingOutbox.SingleAsync();
        Assert.Equal("PENDING", row.DeliveryState); Assert.Equal(0, row.AttemptCount);
        Assert.Equal(original.EnvelopeJson, row.EnvelopeJson); Assert.Equal(original.TripId, row.TripId);
        Assert.Equal(original.MatchingRound, row.MatchingRound); Assert.Equal(original.CreatedAt, row.CreatedAt);
        Assert.Null(row.LeaseToken); Assert.Null(row.ConfirmedAt);
        Assert.Equal(catalog, await Catalog(options)); Assert.Equal(business, await Business(options));
    }

    private sealed class Permit : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid trip, int round, CancellationToken ct) => Task.FromResult(CandidateStartVerdict.Permitted);
    }
}
