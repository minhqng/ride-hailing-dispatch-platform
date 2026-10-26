using System.Data.Common;
using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;

namespace Driver.Tests;

// W10 B-owned compensation proofs. A's connected Saga is not available in
// this build, so these tests exercise the Driver-owned exact primitive that an
// approved Saga adapter must call: the original (D,T,R) with an explicit
// release reason. They prove local idempotency, stale fencing, outage
// reconciliation and the pre-start boundary; they do not claim connected A
// integration.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverCompensationTests(DriverPostgresFixture pg)
{
    private const int Round = 7;

    private DbContextOptions<DriverDbContext> PgOptions() => pg.PgOptions();

    private sealed record Reserved(string DriverId, Guid TripId, Guid ReservationId,
        int Version, ManualTimeProvider Clock);

    private async Task<Reserved> ReservedAsync()
    {
        var driverId = "w10-comp-" + Guid.NewGuid().ToString("N");
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var clock = DriverBuilders.Clock();
        await DriverSeed.SeedAvailableAsync(PgOptions(), driverId, 0);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), clock)
            .ReserveAsync(new ReserveDriverRequest(driverId, tripId, reservationId, 0)
            {
                Lineage = new DriverEventLineage(Round, "flow-" + driverId, "reserve-" + driverId),
            }));
        return new Reserved(driverId, tripId, reservationId, 1, clock);
    }

    private async Task<DriverOutboxRecord[]> Intents(string driverId)
    {
        await using var db = new DriverDbContext(PgOptions());
        return await db.Outbox.AsNoTracking().Where(x => x.DriverId == driverId)
            .OrderBy(x => x.AggregateVersion).ToArrayAsync();
    }

    private ReleaseDriverRequest Compensation(Reserved r, string? reason = "cancelled",
        DriverEventLineage? lineage = null) =>
        new(r.DriverId, r.TripId, r.ReservationId, reason)
        {
            Lineage = lineage ?? new DriverEventLineage(Round, "saga-compensation", "payment-authorization-failed"),
        };

    private static string UnreachableConnectionString() =>
        "Host=127.0.0.1;Port=1;Database=driver_db;Username=driver_app;" +
        "Password=compensation-test-only;Timeout=1;Command Timeout=1;Pooling=false";

    private static DbContextOptions<DriverDbContext> Unreachable() =>
        new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql(UnreachableConnectionString()).Options;

    [Fact]
    public async Task PaymentAuthorizationFailureReleasesOnlyTheExactOriginalAssignment()
    {
        var r = await ReservedAsync();
        var outcome = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r));

        var released = Assert.IsType<ReleaseDriverOutcome.Released>(outcome);
        Assert.Equal(2, released.Version);
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Null(row.ReservationId);
        Assert.Null(row.ReservedTripId);

        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.ReleasedAt);
        Assert.Equal("cancelled", history.ReleaseReason);
        Assert.Null(history.StartedAt);

        var intents = await Intents(r.DriverId);
        Assert.Equal(2, intents.Length);
        var intent = Assert.Single(intents, x => x.MessageType == DriverTransitionEvents.ReservationReleased);
        Assert.Equal(2, intent.AggregateVersion);
        Assert.Equal(r.TripId, intent.TripId);
        Assert.Equal(r.ReservationId, intent.ReservationId);
        Assert.Equal(Round, intent.MatchingRound);
        Assert.Equal("saga-compensation", intent.CorrelationId);
        Assert.Equal("payment-authorization-failed", intent.CausationId);
        Assert.DoesNotContain(intents, x => x.MessageType == DriverTransitionEvents.Available);

        var query = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, r.TripId, r.ReservationId));
        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(query);
    }

    [Fact]
    public async Task RepeatedCompensationIsIdempotentAndNeverRewritesTheFirstReason()
    {
        var r = await ReservedAsync();
        var service = DriverBuilders.ReleaseService(PgOptions(), r.Clock);
        Assert.IsType<ReleaseDriverOutcome.Released>(await service.ReleaseAsync(Compensation(r, "cancelled")));
        var intents = await Intents(r.DriverId);

        var replay = await service.ReleaseAsync(Compensation(r, "rejected"));
        var replayOutcome = Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(replay);
        Assert.Equal(2, replayOutcome.Version);

        var again = await service.ReleaseAsync(Compensation(r, "rescue"));
        Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(again);

        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Equal("cancelled", history.ReleaseReason);
        Assert.Equal(2, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);
        var after = await Intents(r.DriverId);
        Assert.Equal(intents.Length, after.Length);
        Assert.Equal(intents[0].MessageId, after[0].MessageId);
        Assert.Equal(intents[1].MessageId, after[1].MessageId);
        Assert.Equal(intents[1].EnvelopeJson, after[1].EnvelopeJson);
    }

    [Fact]
    public async Task LostCompensationResponseReconcilesTheOriginalReservationIdentity()
    {
        var r = await ReservedAsync();
        var losingOptions = new DbContextOptionsBuilder<DriverDbContext>(PgOptions())
            .AddInterceptors(new LoseCommit()).Options;
        var lost = await DriverBuilders.ReleaseService(losingOptions, r.Clock)
            .ReleaseAsync(Compensation(r));
        Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(lost);

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(2, row.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.ReleasedAt);
        Assert.Equal("cancelled", history.ReleaseReason);
        var original = Assert.Single(await Intents(r.DriverId),
            x => x.MessageType == DriverTransitionEvents.ReservationReleased);

        var replay = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r));
        Assert.IsType<ReleaseDriverOutcome.ReplayAlreadyReleased>(replay);
        var after = Assert.Single(await Intents(r.DriverId),
            x => x.MessageType == DriverTransitionEvents.ReservationReleased);
        Assert.Equal(original.MessageId, after.MessageId);
        Assert.Equal(original.EnvelopeJson, after.EnvelopeJson);

        await using var db = new DriverDbContext(PgOptions());
        Assert.Equal(1, await db.ReservationHistory.CountAsync(x => x.ReservationId == r.ReservationId));
        Assert.Equal(2, await db.Outbox.CountAsync(x => x.DriverId == r.DriverId));
    }

    [Fact]
    public async Task DriverOutageRemainsUnresolvedAndRetryReconcilesWithoutInventingState()
    {
        var r = await ReservedAsync();
        var outage = await DriverBuilders.ReleaseService(Unreachable(), r.Clock)
            .ReleaseAsync(Compensation(r));
        Assert.IsType<ReleaseDriverOutcome.DependencyUnavailable>(outage);

        // The outage is UNKNOWN, never reported as rejected or released.
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Null(history.ReleasedAt);
        Assert.DoesNotContain(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);

        Assert.IsType<ReleaseDriverOutcome.Released>(await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r)));
        Assert.Equal(2, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);
        Assert.NotNull((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.ReleasedAt);
        Assert.Single(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);
    }

    [Fact]
    public async Task DriverOutageDuringStartIsRetriedAgainstTheSameExactCommand()
    {
        var r = await ReservedAsync();
        var request = new DriverTripLifecycleRequest(r.DriverId, r.TripId, r.ReservationId, Round, 1,
            "trip-authority-test", Guid.NewGuid(),
            new DriverEventLineage(Round, "start-flow", "start-command"));
        var outage = await new MarkTripStartedService(Unreachable(), r.Clock,
            DriverBuilders.DeferredProjection(), new AlwaysGrantedAuthority()).StartAsync(request);
        Assert.IsType<DriverTripLifecycleOutcome.DependencyUnavailable>(outage);
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.StartedAt);
        Assert.DoesNotContain(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.TripStarted);

        var retried = await new MarkTripStartedService(PgOptions(), r.Clock,
            DriverBuilders.DeferredProjection(), new AlwaysGrantedAuthority()).StartAsync(request);
        Assert.Equal(2, Assert.IsType<DriverTripLifecycleOutcome.Applied>(retried).Version);
        Assert.Single(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.TripStarted);
    }

    [Fact]
    public async Task LateCompensationCannotReleaseANewerReservationOrRewriteHistory()
    {
        var r = await ReservedAsync();
        Assert.IsType<ReleaseDriverOutcome.Released>(await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r, "cancelled")));

        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), r.Clock)
            .ReserveAsync(new ReserveDriverRequest(r.DriverId, t2, r2, 2)
            {
                Lineage = new DriverEventLineage(Round, "flow-r2", "reserve-r2"),
            }));

        var late = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r, "rescue"));
        Assert.Equal("stale-reservation",
            Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(late).Reason);

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(r2, row.ReservationId);
        Assert.Equal(t2, row.ReservedTripId);
        Assert.Equal(3, row.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Equal("cancelled", history.ReleaseReason);
        Assert.Single(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);

        var query = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, r.TripId, r.ReservationId));
        Assert.IsType<QueryReservationOutcome.HistoricallyReleased>(query);
        var current = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, t2, r2));
        Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(current);
    }

    [Fact]
    public async Task PreStartCompensationCannotUndoOnTripOrMintReleaseEvidence()
    {
        var r = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripStartedService(
                PgOptions(), r.Clock, DriverBuilders.DeferredProjection(), new AlwaysGrantedAuthority())
            .StartAsync(new DriverTripLifecycleRequest(r.DriverId, r.TripId, r.ReservationId, Round, 1,
                "trip-authority-test", Guid.NewGuid(),
                new DriverEventLineage(Round, "start-flow", "start-command"))));

        var outcome = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r));
        Assert.Equal("on-trip", Assert.IsType<ReleaseDriverOutcome.NotApplicable>(outcome).Reason);

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Equal(r.ReservationId, row.ReservationId);
        Assert.Equal(r.TripId, row.ReservedTripId);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.StartedAt);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);
        Assert.DoesNotContain(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);
    }

    [Fact]
    public async Task RepeatedCompensationAfterCompletionIsTerminalNotRelease()
    {
        var r = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripStartedService(
                PgOptions(), r.Clock, DriverBuilders.DeferredProjection(), new AlwaysGrantedAuthority())
            .StartAsync(new DriverTripLifecycleRequest(r.DriverId, r.TripId, r.ReservationId, Round, 1,
                "trip-authority-test", Guid.NewGuid(),
                new DriverEventLineage(Round, "start-flow", "start-command"))));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripCompletedService(
                PgOptions(), r.Clock, DriverBuilders.DeferredProjection(), new AlwaysGrantedAuthority())
            .CompleteAsync(new DriverTripLifecycleRequest(r.DriverId, r.TripId, r.ReservationId, Round, 2,
                "trip-authority-test", Guid.NewGuid(),
                new DriverEventLineage(Round, "complete-flow", "complete-command"))));

        var outcome = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(Compensation(r));
        Assert.Equal("trip-completed", Assert.IsType<ReleaseDriverOutcome.NotApplicable>(outcome).Reason);
        Assert.Equal(3, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.CompletedAt);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);
        Assert.DoesNotContain(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);

        var query = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, r.TripId, r.ReservationId));
        Assert.IsType<QueryReservationOutcome.HistoricallyCompleted>(query);
    }

    [Fact]
    public async Task DuplicateConcurrentCompensationProducesOneTransitionAndOneReplay()
    {
        for (var run = 0; run < 3; run++)
        {
            var r = await ReservedAsync();
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));
            var a = DriverBuilders.ReleaseService(PgOptions(), r.Clock);
            var b = DriverBuilders.ReleaseService(PgOptions(), r.Clock);
            var request = Compensation(r);

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await a.ReleaseAsync(request);
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await b.ReleaseAsync(request);
            });
            var outcomes = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));

            Assert.Single(outcomes, x => x is ReleaseDriverOutcome.Released);
            Assert.Single(outcomes, x => x is ReleaseDriverOutcome.ReplayAlreadyReleased);
            var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.Available, row.Status);
            Assert.Equal(2, row.Version);
            Assert.Single(await Intents(r.DriverId),
                x => x.MessageType == DriverTransitionEvents.ReservationReleased);
            Assert.Equal(2, (await Intents(r.DriverId)).Length);
        }
    }

    private sealed class AlwaysGrantedAuthority : ITripLifecycleAuthority
    {
        public Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation,
            DriverTripLifecycleRequest command, CancellationToken ct) =>
            Task.FromResult(new TripLifecycleEvidence(TripLifecyclePermission.Granted, operation, command));
    }

    private sealed class LoseCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction transaction,
            TransactionEndEventData data, CancellationToken ct = default) =>
            throw new NpgsqlException("Lost acknowledgment", new IOException());
    }

    private sealed class StartGate(int parties)
    {
        private int _arrived;
        private readonly TaskCompletionSource _released =
            new(TaskCreationOptions.RunContinuationsAsynchronously);

        public Task WaitAsync(CancellationToken ct)
        {
            if (Interlocked.Increment(ref _arrived) == parties)
                _released.TrySetResult();
            return _released.Task.WaitAsync(TimeSpan.FromSeconds(60), ct);
        }
    }
}
