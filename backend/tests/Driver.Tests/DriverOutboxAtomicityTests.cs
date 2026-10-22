using System.Data.Common;
using System.Text.Json;
using Driver.Application;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using RideHailing.Messaging;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverOutboxAtomicityTests(DriverPostgresFixture pg) : IClassFixture<RedisTestHost>
{
    private static string Id() => "outbox-" + Guid.NewGuid().ToString("N");
    private async Task<DriverOutboxRecord[]> Events(string id)
    {
        await using var db = new DriverDbContext(pg.PgOptions());
        return await db.Outbox.Where(x => x.DriverId == id).OrderBy(x => x.AggregateVersion).ToArrayAsync();
    }

    [Fact]
    public async Task ReserveReleaseFreezeOriginalLineageAndReplayIdentity()
    {
        var id = Id();
        await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 7);
        var request = new ReserveDriverRequest(id, Guid.NewGuid(), Guid.NewGuid(), 7,
            new(4, "original-flow", "reserve-command"));
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(request));
        var first = Assert.Single(await Events(id));
        Assert.Equal(8, first.AggregateVersion);
        Assert.Equal(DriverTransitionEvents.Reserved, first.MessageType);
        Assert.Equal(DriverBuilders.T0.UtcDateTime, first.OccurredAt);
        var envelope = JsonSerializer.Deserialize<MessageEnvelopeV1<DriverTransitionPayload>>(first.EnvelopeJson)!;
        envelope.Validate();
        Assert.Equal(request.TripId, envelope.Payload.TripId);
        Assert.Equal(request.ReservationId, envelope.Payload.ReservationId);
        Assert.Equal(4, envelope.Payload.MatchingRound);
        var changed = request with { ExpectedVersion = 99, Lineage = new(9, "wrong", "wrong") };
        Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(changed));
        Assert.Equal(first.EnvelopeJson, Assert.Single(await Events(id)).EnvelopeJson);
        Assert.Equal(first.MessageId, Assert.Single(await Events(id)).MessageId);
        var release = new ReleaseDriverRequest(id, request.TripId, request.ReservationId, "cancelled",
            new(99, null, "release-command"));
        Assert.IsType<ReleaseDriverOutcome.Released>(await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(release));
        Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(release));
        var events = await Events(id);
        Assert.Equal(2, events.Length);
        var released = events[1];
        Assert.Equal(DriverTransitionEvents.ReservationReleased, released.MessageType);
        Assert.Equal(9, released.AggregateVersion);
        Assert.Equal(4, released.MatchingRound);
        Assert.Equal("original-flow", released.CorrelationId);
        Assert.Equal("release-command", released.CausationId);
        var next = new ReserveDriverRequest(id, Guid.NewGuid(), Guid.NewGuid(), 9);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(next));
        Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(release));
        Assert.Equal(3, (await Events(id)).Length);
    }

    [Fact]
    public async Task NullFirstLineageRemainsNullAndReleaseDoesNotReuseReserveCausation()
    {
        var id = Id();
        await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        var r = new ReserveDriverRequest(id, Guid.NewGuid(), Guid.NewGuid(), 0);
        await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(r);
        var before = Assert.Single(await Events(id));
        await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(r with { Lineage = new(5, "late", "late") });
        await using var db = new DriverDbContext(pg.PgOptions());
        var history = await db.ReservationHistory.SingleAsync(x => x.ReservationId == r.ReservationId);
        Assert.Null(history.MatchingRound);
        Assert.Null(history.CorrelationId);
        Assert.Null(history.CausationId);
        Assert.Equal(before.EnvelopeJson, Assert.Single(await Events(id)).EnvelopeJson);
        await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(new(id, r.TripId, r.ReservationId));
        Assert.All(await Events(id), x => { Assert.Null(x.MatchingRound); Assert.Null(x.CorrelationId); Assert.Null(x.CausationId); });
    }

    [Fact]
    public async Task HistoricalReservationReplayDoesNotFabricateAnEvent()
    {
        var id = Id(); var trip = Guid.NewGuid(); var r = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(pg.PgOptions(), id, 2, r, trip);
        Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(new(id, trip, r, 1)));
        Assert.Empty(await Events(id));
    }

    [Fact]
    public async Task PermanentNegativeAndUnsupportedLifecycleCreateNoSuccessEvent()
    {
        var id = Id();
        await DriverSeed.SeedOfflineAsync(pg.PgOptions(), id, 0);
        var r = new ReserveDriverRequest(id, Guid.NewGuid(), Guid.NewGuid(), 0);
        Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(r));
        Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(r));
        Assert.Empty(await Events(id));
        var onTrip = Id();
        await DriverSeed.SeedAsync(pg.PgOptions(), DriverRecord.Create(onTrip, "ON_TRIP", 2, Guid.NewGuid(), Guid.NewGuid(), DriverBuilders.T0.UtcDateTime));
        Assert.IsType<GoOfflineOutcome.NotAvailable>(await DriverBuilders.GoOfflineService(pg.PgOptions()).GoOfflineAsync(new(onTrip, 2)));
        Assert.IsType<ReleaseDriverOutcome.NotApplicable>(await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(new(onTrip, Guid.NewGuid(), Guid.NewGuid())));
        Assert.Empty(await Events(onTrip));
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task FailureAroundOutboxSaveRollsBackStateAndHistory(bool afterInsert)
    {
        var id = Id(); await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        var options = new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions())
            .AddInterceptors(new FailOutboxSave(afterInsert)).Options;
        await Assert.ThrowsAsync<InvalidOperationException>(() => DriverBuilders.Service(options)
            .ReserveAsync(new(id, Guid.NewGuid(), Guid.NewGuid(), 0)));
        Assert.Equal("AVAILABLE", (await DriverSeed.LoadAsync(pg.PgOptions(), id))!.Status);
        Assert.Equal(0, (await DriverSeed.LoadAsync(pg.PgOptions(), id))!.Version);
        Assert.Empty(await Events(id));
        await using var db = new DriverDbContext(pg.PgOptions());
        Assert.Empty(await db.ReservationHistory.Where(x => x.DriverId == id).ToArrayAsync());
    }

    [Fact]
    public async Task UniqueIntentFailureRollsBackBusinessMutation()
    {
        var id = Id(); await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        await using (var db = new DriverDbContext(pg.PgOptions()))
        {
            // Conflicting durable intent is a corruption fault fixture, never a success seam.
            db.Outbox.Add(new() { MessageId = Guid.NewGuid(), DriverId = id, AggregateVersion = 1,
                MessageType = DriverTransitionEvents.Offline, EnvelopeJson = "{}", OccurredAt = DriverBuilders.T0.UtcDateTime });
            await db.SaveChangesAsync();
        }
        await Assert.ThrowsAsync<DbUpdateException>(() => DriverBuilders.GoOfflineService(pg.PgOptions()).GoOfflineAsync(new(id, 0)));
        Assert.Equal("AVAILABLE", (await DriverSeed.LoadAsync(pg.PgOptions(), id))!.Status);
        Assert.Equal(0, (await DriverSeed.LoadAsync(pg.PgOptions(), id))!.Version);
        Assert.Single(await Events(id));
    }

    [Fact]
    public async Task LostCommitAcknowledgmentReplaysOriginalDurableIntent()
    {
        var id = Id(); await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        var request = new ReserveDriverRequest(id, Guid.NewGuid(), Guid.NewGuid(), 0);
        var options = new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions()).AddInterceptors(new LoseCommit()).Options;
        var lost = await DriverBuilders.Service(options).ReserveAsync(request);
        Assert.IsType<ReserveDriverOutcome.DependencyUnavailable>(lost);
        var first = Assert.Single(await Events(id));
        Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(await DriverBuilders.Service(pg.PgOptions()).ReserveAsync(request));
        Assert.Equal(first.MessageId, Assert.Single(await Events(id)).MessageId);
        Assert.Equal(first.EnvelopeJson, Assert.Single(await Events(id)).EnvelopeJson);
    }

    [Theory]
    [InlineData(false)] [InlineData(true)]
    public async Task FailedReleaseRollsBackExactOwnershipHistoryAndOutgoingIntent(bool afterInsert)
    {
        var id = Id(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(pg.PgOptions(), id, 3, reservation, trip);
        var options = new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions())
            .AddInterceptors(new FailOutboxSave(afterInsert)).Options;
        await Assert.ThrowsAsync<InvalidOperationException>(() => DriverBuilders.ReleaseService(options).ReleaseAsync(new(id, trip, reservation)));
        var row = (await DriverSeed.LoadAsync(pg.PgOptions(), id))!;
        Assert.Equal("RESERVED", row.Status); Assert.Equal(3, row.Version); Assert.Equal(reservation, row.ReservationId);
        Assert.Null((await DriverSeed.LoadHistoryAsync(pg.PgOptions(), reservation))!.ReleasedAt);
        Assert.Empty(await Events(id));
    }

    [Fact]
    public async Task LostReleaseCommitAcknowledgmentReplaysOriginalReleaseIdentity()
    {
        var id = Id(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(pg.PgOptions(), id, 3, reservation, trip);
        var options = new DbContextOptionsBuilder<DriverDbContext>(pg.PgOptions()).AddInterceptors(new LoseCommit()).Options;
        Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(await DriverBuilders.ReleaseService(options).ReleaseAsync(new(id, trip, reservation)));
        var original = Assert.Single(await Events(id));
        Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(await DriverBuilders.ReleaseService(pg.PgOptions()).ReleaseAsync(new(id, trip, reservation)));
        Assert.Equal(original.MessageId, Assert.Single(await Events(id)).MessageId);
        Assert.Equal(original.EnvelopeJson, Assert.Single(await Events(id)).EnvelopeJson);
    }

    private sealed class LoseCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction transaction, TransactionEndEventData data,
            CancellationToken ct = default) => throw new Npgsql.NpgsqlException("Lost acknowledgment", new IOException());
    }
    private sealed class FailOutboxSave(bool afterInsert) : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData data,
            InterceptionResult<int> result, CancellationToken ct = default) => afterInsert
                ? ValueTask.FromResult(result) : throw new InvalidOperationException("Injected before outbox insert");
        public override ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData data, int result,
            CancellationToken ct = default) => afterInsert
                ? throw new InvalidOperationException("Injected after insert before commit") : ValueTask.FromResult(result);
    }
}
