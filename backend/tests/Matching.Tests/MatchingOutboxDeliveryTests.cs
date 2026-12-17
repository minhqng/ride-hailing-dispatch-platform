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
public sealed class MatchingOutboxDeliveryTests(MatchingPostgresFixture pg, MatchingRedisFixture redis) : IClassFixture<MatchingRedisFixture>
{
    private readonly ManualTimeProvider clock = new(MatchingTestBuilders.T0);
    private static OutboxDeliveryOptions Policy(int attempts = 3) => new(attempts, TimeSpan.FromSeconds(10), TimeSpan.FromSeconds(5));
    private async Task<DbContextOptions<MatchingDbContext>> Database(string? target = null)
    {
        var cs = new NpgsqlConnectionStringBuilder(pg.ConnectionString) { Database = "outbox_" + Guid.NewGuid().ToString("N") };
        await using var admin = new NpgsqlConnection(pg.ConnectionString);
        await admin.OpenAsync();
        await using var create = new NpgsqlCommand($"CREATE DATABASE \"{cs.Database}\"", admin);
        await create.ExecuteNonQueryAsync();
        var options = new DbContextOptionsBuilder<MatchingDbContext>().UseNpgsql(cs.ConnectionString).Options;
        await using var db = new MatchingDbContext(options);
        await db.GetService<IMigrator>().MigrateAsync(target);
        return options;
    }
    private MatchingOutboxStore Store(DbContextOptions<MatchingDbContext> options, int attempts = 3) => new(options, clock, Policy(attempts));
    private async Task<MatchingOutboxRecord> Seed(DbContextOptions<MatchingDbContext> options)
    {
        await redis.FlushAsync();
        var trip = Guid.NewGuid();
        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1, MatchingTestBuilders.T0,
            "delivery-flow", "original-command", trip.ToString("D"), 1, new(trip, 0, 10.7, 106.6));
        var policy = new ProgressiveMatchingPolicy("delivery-test", MatchingPolicy.Default,
            MatchingPolicy.Default with { RadiusMeters = MatchingPolicy.Default.RadiusMeters + 1000 },
            MatchingPolicy.Default with { RadiusMeters = MatchingPolicy.Default.RadiusMeters + 2000 });
        Assert.True((await new RideRequestedIntakeService(options, policy, clock).AcceptAsync(message)).AckEligible);
        var service = new ProgressiveMatchingService(options, new CandidateDiscoveryAdapter(redis.Mux), new Permit(), clock);
        for (var i = 0; i < 3; i++) await service.OpenStageAsync(trip, 0, i);
        var ready = (await service.InspectAsync(trip, 0))!;
        Assert.Equal("NO_DRIVER", (await service.CompleteNoDriverAsync(trip, 0, ready.WorkflowVersion)).State!.RoundStatus);
        await using var db = new MatchingDbContext(options);
        // Delivery mechanics are orthogonal to progress facts; retain only the
        // terminal intent this fixture exercises.
        await db.MatchingOutbox.Where(x => x.MessageType == "MatchingProgressed").ExecuteDeleteAsync();
        return await db.MatchingOutbox.SingleAsync(x => x.TripId == trip);
    }

    [Fact]
    public async Task CompetingWorkersClaimOnceAndConfirmationRequiresCurrentToken()
    {
        var options = await Database(); var original = await Seed(options);
        var start = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        async Task<IReadOnlyList<MatchingOutboxRecord>> Claim(string worker) { await start.Task; return await Store(options).ClaimAsync(worker, 1); }
        var a = Claim("a"); var b = Claim("b"); start.SetResult();
        var results = await Task.WhenAll(a, b);
        var lease = Assert.Single(results.SelectMany(x => x));
        Assert.Equal(1, lease.AttemptCount);
        Assert.False(await Store(options).SettleAsync(original.MessageId, "foreign", lease.LeaseToken!.Value, PublishOutcome.Confirmed));
        Assert.True(await Store(options).SettleAsync(original.MessageId, lease.WorkerId!, lease.LeaseToken.Value, PublishOutcome.Confirmed));
        Assert.False(await Store(options).SettleAsync(original.MessageId, lease.WorkerId!, lease.LeaseToken.Value, PublishOutcome.Confirmed));
        await using var db = new MatchingDbContext(options);
        var sent = await db.Set<MatchingOutboxRecord>().SingleAsync();
        Assert.Equal("SENT", sent.DeliveryState); Assert.NotNull(sent.ConfirmedAt);
        Assert.Equal(original.EnvelopeJson, sent.EnvelopeJson); Assert.Equal(original.MessageId, sent.MessageId);
    }

    [Fact]
    public async Task UnknownRetriesOnlyWhenDueThenExpiryReclaimsAndRejectsStaleSettlement()
    {
        var options = await Database(); var original = await Seed(options);
        var store = Store(options); var first = Assert.Single(await store.ClaimAsync("a", 1));
        Assert.True(await store.SettleAsync(first.MessageId, "a", first.LeaseToken!.Value, PublishOutcome.Unknown, "confirm-lost"));
        await using (var db = new MatchingDbContext(options))
        {
            var row = await db.Set<MatchingOutboxRecord>().SingleAsync();
            Assert.Equal("RETRY_WAIT", row.DeliveryState); Assert.Null(row.ConfirmedAt);
        }
        Assert.Empty(await store.ClaimAsync("b", 1));
        clock.Advance(TimeSpan.FromSeconds(5));
        var second = Assert.Single(await store.ClaimAsync("b", 1));
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.False(await store.SettleAsync(second.MessageId, "b", second.LeaseToken!.Value, PublishOutcome.Confirmed));
        var third = Assert.Single(await store.ClaimAsync("c", 1));
        Assert.Equal(3, third.AttemptCount); Assert.NotEqual(second.LeaseToken, third.LeaseToken);
        Assert.Equal(original.EnvelopeJson, third.EnvelopeJson);
        Assert.False(await store.SettleAsync(second.MessageId, "b", second.LeaseToken.Value, PublishOutcome.Confirmed));
        clock.Advance(TimeSpan.FromSeconds(10));
        Assert.Empty(await store.ClaimAsync("d", 1));
        await using var final = new MatchingDbContext(options);
        var parked = await final.Set<MatchingOutboxRecord>().SingleAsync();
        Assert.Equal("PARKED", parked.DeliveryState); Assert.Equal(3, parked.AttemptCount);
        Assert.Null(parked.LeaseToken); Assert.Null(parked.LeaseExpiresAt); Assert.Null(parked.WorkerId);
        Assert.Null(parked.ConfirmedAt); Assert.Equal(original.EnvelopeJson, parked.EnvelopeJson);
    }

    [Theory]
    [InlineData(PublishOutcome.Nacked)] [InlineData(PublishOutcome.Unroutable)] [InlineData(PublishOutcome.Unknown)]
    public async Task FinalUnconfirmedAttemptParksWithoutInventingConfirmation(PublishOutcome outcome)
    {
        var options = await Database(); await Seed(options);
        var store = Store(options, 1); var lease = Assert.Single(await store.ClaimAsync("a", 1));
        Assert.True(await store.SettleAsync(lease.MessageId, "a", lease.LeaseToken!.Value, outcome));
        await using var db = new MatchingDbContext(options);
        var row = await db.Set<MatchingOutboxRecord>().SingleAsync();
        Assert.Equal("PARKED", row.DeliveryState); Assert.Null(row.ConfirmedAt);
    }

    [Fact]
    public async Task SkipLockedAllowsIndependentRowsWithoutWaitingForBusyRow()
    {
        var options = await Database(); var busy = await Seed(options); var free = await Seed(options);
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync();
        await db.Set<MatchingOutboxRecord>().FromSqlInterpolated($"SELECT * FROM matching_outbox WHERE \"MessageId\" = {busy.MessageId} FOR UPDATE").ToListAsync();
        var claimed = Assert.Single(await Store(options).ClaimAsync("independent", 2).WaitAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(free.MessageId, claimed.MessageId);
        await tx.RollbackAsync();
        Assert.Single(await Store(options).ClaimAsync("other", 2));
    }

    [Fact]
    public async Task ImmutableIntentAndPopulatedDeliveryDowngradeAreDatabaseGuarded()
    {
        var options = await Database(); var original = await Seed(options);
        await using var db = new MatchingDbContext(options);
        Assert.False(db.Database.HasPendingModelChanges());
        await Assert.ThrowsAsync<PostgresException>(() => db.Database.ExecuteSqlInterpolatedAsync(
            $"UPDATE matching_outbox SET \"EnvelopeJson\" = '{{}}'::jsonb WHERE \"MessageId\" = {original.MessageId}"));
        await Store(options).ClaimAsync("worker", 1);
        await Assert.ThrowsAsync<PostgresException>(() => db.GetService<IMigrator>().MigrateAsync("20261020090345_AddProgressiveMatching"));
        await using var read = new MatchingDbContext(options);
        Assert.Equal(original.EnvelopeJson, (await read.Set<MatchingOutboxRecord>().SingleAsync()).EnvelopeJson);
        Assert.Equal("LEASED", (await read.Set<MatchingOutboxRecord>().SingleAsync()).DeliveryState);
    }

    [Fact]
    public async Task CancellationAfterTerminalKeepsOriginalEnvelopeAndDeliveryNeverMutatesRound()
    {
        var options = await Database(); var original = await Seed(options);
        var service = new ProgressiveMatchingService(options, new CandidateDiscoveryAdapter(redis.Mux), new Permit(), clock);
        var before = (await service.InspectAsync(original.TripId, 0))!;
        var cancelled = (await service.ObserveCancellationAsync(original.TripId, 0, 2)).State!;
        Assert.True(cancelled.WorkflowVersion > before.WorkflowVersion);
        await using var db = new MatchingDbContext(options);
        var stages = await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(s)::text AS \"Value\" FROM matching_stages s ORDER BY \"StageNo\"").ToArrayAsync();
        var attempts = await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(a)::text AS \"Value\" FROM matching_attempts a ORDER BY ordinal").ToArrayAsync();
        var store = Store(options); var lease = Assert.Single(await store.ClaimAsync("a", 1));
        Assert.Equal(original.EnvelopeJson, lease.EnvelopeJson);
        Assert.Equal(original.MessageId, lease.MessageId);
        Assert.True(await store.SettleAsync(lease.MessageId, "a", lease.LeaseToken!.Value, PublishOutcome.Unknown));
        var after = (await service.InspectAsync(original.TripId, 0))!;
        Assert.Equal(cancelled.WorkflowVersion, after.WorkflowVersion);
        Assert.Equal(cancelled.ResultIdentity, after.ResultIdentity);
        Assert.Equal("NO_DRIVER", after.RoundStatus);
        Assert.Equal(stages, await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(s)::text AS \"Value\" FROM matching_stages s ORDER BY \"StageNo\"").ToArrayAsync());
        Assert.Equal(attempts, await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(a)::text AS \"Value\" FROM matching_attempts a ORDER BY ordinal").ToArrayAsync());
        Assert.Equal(original.EnvelopeJson, (await db.MatchingOutbox.SingleAsync()).EnvelopeJson);
    }
    private sealed class Permit : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int round, CancellationToken ct) => Task.FromResult(CandidateStartVerdict.Permitted);
    }

    [Fact]
    public async Task ExistingPendingW8IntentUpgradesWithoutChangingOriginalIdentityOrTerminalState()
    {
        var options = await Database(); var original = await Seed(options);
        await using var db = new MatchingDbContext(options);
        var round = await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(r)::text AS \"Value\" FROM matching_rounds r").SingleAsync();
        await db.GetService<IMigrator>().MigrateAsync("20261020090345_AddProgressiveMatching");
        var before = await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(o)::text AS \"Value\" FROM matching_outbox o").SingleAsync();
        await db.Database.MigrateAsync();
        Assert.False(db.Database.HasPendingModelChanges());
        var after = await db.MatchingOutbox.AsNoTracking().SingleAsync();
        Assert.Equal(original.MessageId, after.MessageId); Assert.Equal(original.TripId, after.TripId);
        Assert.Equal(original.MatchingRound, after.MatchingRound); Assert.Equal(original.MessageType, after.MessageType);
        Assert.Equal(original.EnvelopeJson, after.EnvelopeJson); Assert.Equal(original.CreatedAt, after.CreatedAt);
        Assert.Equal("PENDING", after.DeliveryState); Assert.Equal(0, after.AttemptCount);
        Assert.Null(after.LeaseToken); Assert.Null(after.ConfirmedAt);
        Assert.Equal(round, await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(r)::text AS \"Value\" FROM matching_rounds r").SingleAsync());
        await db.GetService<IMigrator>().MigrateAsync("20261020090345_AddProgressiveMatching");
        Assert.Equal(before, await db.Database.SqlQueryRaw<string>("SELECT to_jsonb(o)::text AS \"Value\" FROM matching_outbox o").SingleAsync());
    }

    [Fact]
    public async Task MidMigrationFailureLeavesOriginalSchemaAndPendingIntentIntact()
    {
        var options = await Database(); var original = await Seed(options);
        await using (var db = new MatchingDbContext(options))
            await db.GetService<IMigrator>().MigrateAsync("20261020090345_AddProgressiveMatching");
        var failing = new DbContextOptionsBuilder<MatchingDbContext>(options).AddInterceptors(new FailMigration()).Options;
        await using (var db = new MatchingDbContext(failing))
            await Assert.ThrowsAsync<InvalidOperationException>(() => db.Database.MigrateAsync());
        await using var clean = new MatchingDbContext(options);
        Assert.Equal(0, await clean.Database.SqlQueryRaw<int>("SELECT count(*)::int AS \"Value\" FROM information_schema.columns WHERE table_name = 'matching_outbox' AND column_name = 'AttemptCount'").SingleAsync());
        Assert.Equal(original.MessageId, await clean.Database.SqlQueryRaw<Guid>("SELECT \"MessageId\" AS \"Value\" FROM matching_outbox").SingleAsync());
        await clean.Database.MigrateAsync();
        Assert.Equal(original.EnvelopeJson, (await clean.MatchingOutbox.SingleAsync()).EnvelopeJson);
    }

    private sealed class FailMigration : Microsoft.EntityFrameworkCore.Diagnostics.DbCommandInterceptor
    {
        public override ValueTask<Microsoft.EntityFrameworkCore.Diagnostics.InterceptionResult<int>> NonQueryExecutingAsync(
            System.Data.Common.DbCommand command, Microsoft.EntityFrameworkCore.Diagnostics.CommandEventData data,
            Microsoft.EntityFrameworkCore.Diagnostics.InterceptionResult<int> result, CancellationToken ct = default) =>
            command.CommandText.Contains("ADD \"LastOutcome\"", StringComparison.Ordinal)
                ? throw new InvalidOperationException("Injected mid-migration failure") : ValueTask.FromResult(result);
    }
}
