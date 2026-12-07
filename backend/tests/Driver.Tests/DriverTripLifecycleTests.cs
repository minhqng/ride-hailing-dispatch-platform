using System.Collections.Concurrent;
using System.Data.Common;
using System.Text.Json;
using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;

namespace Driver.Tests;

// W10 B-owned ride-lifecycle proofs against real PostgreSQL. Every scenario
// starts from a genuinely reserved row (real ReserveDriverService + history),
// supplies controlled Trip authority evidence, and asserts the persisted row,
// version, history receipt and immutable local intent. No sleeps establish
// ordering; concurrent cases use a deterministic start gate and the final
// database is the oracle.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverTripLifecycleTests(DriverPostgresFixture pg)
{
    private const int Round = 7;
    private const string Source = "trip-authority-test";

    private DbContextOptions<DriverDbContext> PgOptions() => pg.PgOptions();

    private sealed record Reserved(string DriverId, Guid TripId, Guid ReservationId,
        int Version, ManualTimeProvider Clock);

    private async Task<Reserved> ReservedAsync(int round = Round)
    {
        var driverId = "w10-life-" + Guid.NewGuid().ToString("N");
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var clock = DriverBuilders.Clock();
        await DriverSeed.SeedAvailableAsync(PgOptions(), driverId, 0);
        var outcome = await DriverBuilders.Service(PgOptions(), clock).ReserveAsync(
            new ReserveDriverRequest(driverId, tripId, reservationId, 0)
            {
                Lineage = new DriverEventLineage(round, "flow-" + driverId, "reserve-" + driverId),
            });
        Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        return new Reserved(driverId, tripId, reservationId, 1, clock);
    }

    private static DriverTripLifecycleRequest StartRequest(Reserved r, int? expectedVersion = null,
        Guid? tripId = null, Guid? reservationId = null, int? round = null, Guid? operationId = null,
        string source = Source, DriverEventLineage? lineage = null) =>
        new(r.DriverId, tripId ?? r.TripId, reservationId ?? r.ReservationId, round ?? Round,
            expectedVersion ?? r.Version, source, operationId ?? Guid.NewGuid(),
            lineage ?? new DriverEventLineage(round ?? Round, "start-flow-" + r.DriverId, "start-" + r.DriverId));

    private static DriverTripLifecycleRequest CompleteRequest(Reserved r, int expectedVersion,
        Guid? tripId = null, Guid? reservationId = null, int? round = null, Guid? operationId = null,
        string source = Source, DriverEventLineage? lineage = null) =>
        new(r.DriverId, tripId ?? r.TripId, reservationId ?? r.ReservationId, round ?? Round,
            expectedVersion, source, operationId ?? Guid.NewGuid(),
            lineage ?? new DriverEventLineage(round ?? Round, "complete-flow-" + r.DriverId, "complete-" + r.DriverId));

    private MarkTripStartedService StartService(
        ITripLifecycleAuthority? authority = null,
        IDriverReservationProjection? projection = null,
        TimeProvider? clock = null,
        DbContextOptions<DriverDbContext>? options = null) =>
        new(options ?? PgOptions(), clock ?? DriverBuilders.Clock(), projection ?? DriverBuilders.DeferredProjection(),
            authority ?? new StubAuthority());

    private MarkTripCompletedService CompleteService(
        ITripLifecycleAuthority? authority = null,
        IDriverReservationProjection? projection = null,
        TimeProvider? clock = null,
        DbContextOptions<DriverDbContext>? options = null) =>
        new(options ?? PgOptions(), clock ?? DriverBuilders.Clock(), projection ?? DriverBuilders.DeferredProjection(),
            authority ?? new StubAuthority());

    private async Task<DriverOutboxRecord[]> Intents(string driverId)
    {
        await using var db = new DriverDbContext(PgOptions());
        return await db.Outbox.Where(x => x.DriverId == driverId)
            .OrderBy(x => x.AggregateVersion).ThenBy(x => x.OccurredAt).ToArrayAsync();
    }

    private static DriverOutboxRecord Only(DriverOutboxRecord[] intents, string type) =>
        Assert.Single(intents, x => x.MessageType == type);

    private static void AssertSameIntents(IReadOnlyList<DriverOutboxRecord> expected,
        IReadOnlyList<DriverOutboxRecord> actual)
    {
        Assert.Equal(expected.Count, actual.Count);
        for (var i = 0; i < expected.Count; i++)
        {
            Assert.Equal(expected[i].MessageId, actual[i].MessageId);
            Assert.Equal(expected[i].MessageType, actual[i].MessageType);
            Assert.Equal(expected[i].AggregateVersion, actual[i].AggregateVersion);
            Assert.Equal(expected[i].EnvelopeJson, actual[i].EnvelopeJson);
        }
    }

    private static void AssertEnvelope(DriverOutboxRecord record, Reserved r, int version,
        string? correlation, string? causation)
    {
        var envelope = JsonSerializer.Deserialize<MessageEnvelopeV1<DriverTransitionPayload>>(
            record.EnvelopeJson)!;
        envelope.Validate();
        Assert.Equal(record.MessageId, envelope.MessageId);
        Assert.Equal(record.MessageType, envelope.MessageType);
        Assert.Equal(r.DriverId, envelope.AggregateId);
        Assert.Equal(version, envelope.AggregateVersion);
        Assert.Equal(r.TripId, envelope.Payload.TripId);
        Assert.Equal(r.ReservationId, envelope.Payload.ReservationId);
        Assert.Equal(Round, envelope.Payload.MatchingRound);
        Assert.Equal(correlation, envelope.CorrelationId);
        Assert.Equal(causation, envelope.CausationId);
    }

    // ---------------------------------------------------------------------
    // Start
    // ---------------------------------------------------------------------

    [Fact]
    public async Task StartPersistsExactTransitionHistoryAndOneImmutableIntent()
    {
        var r = await ReservedAsync();
        var projection = new RecordingProjection();
        var authority = new StubAuthority();
        var request = StartRequest(r);

        var outcome = await StartService(authority, projection, r.Clock).StartAsync(request);

        var applied = Assert.IsType<DriverTripLifecycleOutcome.Applied>(outcome);
        Assert.Equal(2, applied.Version);
        Assert.Equal(ReservationProjectionResult.Applied, applied.Projection.Result);
        Assert.Equal(1, authority.Calls);

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Equal(r.ReservationId, row.ReservationId);
        Assert.Equal(r.TripId, row.ReservedTripId);

        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Equal(r.Clock.GetUtcNow().UtcDateTime, history.StartedAt);
        Assert.Equal(2, history.VersionAtStart);
        Assert.Equal(1, history.StartExpectedVersion);
        Assert.Equal(Source, history.StartSource);
        Assert.Equal(request.OperationId, history.StartOperationId);
        Assert.True(history.StartLineagePresent);
        Assert.Equal(Round, history.StartLineageRound);
        Assert.Equal("start-flow-" + r.DriverId, history.StartCorrelationId);
        Assert.Equal("start-" + r.DriverId, history.StartCausationId);
        Assert.Null(history.CompletedAt);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);

        var intents = await Intents(r.DriverId);
        Assert.Equal(2, intents.Length);
        Only(intents, DriverTransitionEvents.Reserved);
        Assert.DoesNotContain(intents, x => x.MessageType == DriverTransitionEvents.Available);
        var started = Only(intents, DriverTransitionEvents.TripStarted);
        Assert.Equal(2, started.AggregateVersion);
        Assert.Equal("start-flow-" + r.DriverId, started.CorrelationId);
        Assert.Equal("start-" + r.DriverId, started.CausationId);
        AssertEnvelope(started, r, 2, "start-flow-" + r.DriverId, "start-" + r.DriverId);
        Assert.Single(projection.Calls);
        Assert.Equal((DriverStatus.OnTrip, 2), projection.Calls.Single());
        await using var db = new DriverDbContext(PgOptions());
        Assert.Equal(1, await db.Outbox.CountAsync(x => x.DriverId == r.DriverId &&
            x.MessageType == DriverTransitionEvents.TripStarted));
    }

    [Fact]
    public async Task StartReplayAfterCompletionReportsOriginalReceiptAndProjectsOnlyCurrentState()
    {
        var r = await ReservedAsync();
        var startRequest = StartRequest(r);
        var started = await StartService(projection: DriverBuilders.DeferredProjection(), clock: r.Clock)
            .StartAsync(startRequest);
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(started);
        var completeRequest = CompleteRequest(r, 2);
        var completed = await CompleteService(clock: r.Clock)
            .CompleteAsync(completeRequest);
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(completed);
        var intentsBefore = await Intents(r.DriverId);
        Assert.Equal(3, intentsBefore.Length);

        // A replayed start is a historical Driver commit: no authority call,
        // no new intent, and only the CURRENT projection may be refreshed.
        var replayAuthority = new StubAuthority();
        var replayProjection = new RecordingProjection();
        var replay = await StartService(replayAuthority, replayProjection, r.Clock)
            .StartAsync(startRequest);

        var historical = Assert.IsType<DriverTripLifecycleOutcome.Replay>(replay);
        Assert.Equal(2, historical.Version);
        Assert.Equal(0, replayAuthority.Calls);
        Assert.Single(replayProjection.Calls);
        Assert.Equal((DriverStatus.Available, 3), replayProjection.Calls.Single());
        AssertSameIntents(intentsBefore, await Intents(r.DriverId));

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(3, row.Version);
        Assert.Null(row.ReservationId);
        Assert.Null(row.ReservedTripId);

        // A newer reservation survives the historical replay untouched.
        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), r.Clock)
            .ReserveAsync(new ReserveDriverRequest(r.DriverId, t2, r2, 3)
            {
                Lineage = new DriverEventLineage(Round, "flow-r2", "reserve-r2"),
            }));
        var afterNewer = await StartService(new StubAuthority(), new RecordingProjection(), r.Clock)
            .StartAsync(startRequest);
        Assert.IsType<DriverTripLifecycleOutcome.Replay>(afterNewer);
        row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(r2, row.ReservationId);
        Assert.Equal(t2, row.ReservedTripId);
        Assert.Equal(4, row.Version);

        var query = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, r.TripId, r.ReservationId));
        var completedHistory = Assert.IsType<QueryReservationOutcome.HistoricallyCompleted>(query);
        Assert.Equal(3, completedHistory.VersionAtCompletion);
    }

    [Fact]
    public async Task NewStartAfterCompletionIsRejectedWithoutMutation()
    {
        var r = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(StartRequest(r)));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await CompleteService(clock: r.Clock).CompleteAsync(CompleteRequest(r, 2)));
        var intentsBefore = await Intents(r.DriverId);
        Assert.Single(intentsBefore, x => x.MessageType == DriverTransitionEvents.TripStarted);

        // A different operation is not a replay: completion cleared the
        // current assignment, so no command may start the consumed ride again.
        var newStart = StartRequest(r, expectedVersion: 3);
        var conflict = Assert.IsType<DriverTripLifecycleOutcome.Conflict>(
            await StartService(clock: r.Clock).StartAsync(newStart));
        Assert.Equal("assignment-mismatch", conflict.Reason);

        AssertSameIntents(intentsBefore, await Intents(r.DriverId));
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(3, row.Version);
        Assert.Null(row.ReservationId);
        Assert.Null(row.ReservedTripId);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.StartedAt);
        Assert.NotNull(history.CompletedAt);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);
    }

    [Fact]
    public async Task StaleReservationCannotStartAfterNewerReservationExists()
    {
        var r = await ReservedAsync();
        var release = DriverBuilders.ReleaseService(PgOptions(), r.Clock);
        Assert.IsType<ReleaseDriverOutcome.Released>(
            await release.ReleaseAsync(DriverBuilders.Release(r.DriverId, r.TripId, r.ReservationId, "rejected")));
        Assert.Equal(2, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);

        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), r.Clock)
            .ReserveAsync(new ReserveDriverRequest(r.DriverId, t2, r2, 2)
            {
                Lineage = new DriverEventLineage(Round, "flow-r2", "reserve-r2"),
            }));

        var before = await Intents(r.DriverId);
        var late = await StartService(clock: r.Clock).StartAsync(StartRequest(r, expectedVersion: 1));
        var conflict = Assert.IsType<DriverTripLifecycleOutcome.Conflict>(late);
        Assert.Equal("assignment-mismatch", conflict.Reason);
        AssertSameIntents(before, await Intents(r.DriverId));

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(r2, row.ReservationId);
        Assert.Equal(t2, row.ReservedTripId);
        Assert.Equal(3, row.Version);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.StartedAt);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), r2))!.StartedAt);
    }

    public static TheoryData<string> StartRejectionCases => new()
    {
        "wrong-trip", "wrong-reservation", "wrong-round", "stale-version",
        "unknown-round", "available", "offline",
    };

    [Theory]
    [MemberData(nameof(StartRejectionCases))]
    public async Task StartRejectsWrongIdentityRoundVersionOrStateWithoutMutation(string testCase)
    {
        if (testCase is "unknown-round" or "available" or "offline")
        {
            var driverId = "w10-life-reject-" + Guid.NewGuid().ToString("N");
            if (testCase == "unknown-round")
                await DriverSeed.SeedReservedAsync(PgOptions(), driverId, 0, Guid.NewGuid(), Guid.NewGuid());
            else if (testCase == "available")
                await DriverSeed.SeedAvailableAsync(PgOptions(), driverId, 0);
            else
                await DriverSeed.SeedOfflineAsync(PgOptions(), driverId, 0);

            var seededRow = await DriverSeed.LoadAsync(PgOptions(), driverId);
            var reservationId = seededRow!.ReservationId ?? Guid.NewGuid();
            var tripId = seededRow.ReservedTripId ?? Guid.NewGuid();
            var round = testCase == "unknown-round" ? 0 : Round;
            var seededRequest = new DriverTripLifecycleRequest(driverId, tripId, reservationId, round, seededRow.Version,
                Source, Guid.NewGuid(), new DriverEventLineage(round, "flow", "start"));
            var outcome = await StartService().StartAsync(seededRequest);
            var seededConflict = Assert.IsType<DriverTripLifecycleOutcome.Conflict>(outcome);
            Assert.Equal(testCase == "unknown-round" ? "round-mismatch" : "assignment-mismatch",
                seededConflict.Reason);
            Assert.Empty(await Intents(driverId));
            Assert.Equal(seededRow.Version, (await DriverSeed.LoadAsync(PgOptions(), driverId))!.Version);
            Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), reservationId))?.StartedAt);
            return;
        }

        var r = await ReservedAsync();
        var before = await Intents(r.DriverId);
        var request = testCase switch
        {
            "wrong-trip" => StartRequest(r, tripId: Guid.NewGuid()),
            "wrong-reservation" => StartRequest(r, reservationId: Guid.NewGuid()),
            "wrong-round" => StartRequest(r, round: Round + 1),
            "stale-version" => StartRequest(r, expectedVersion: 0),
            _ => throw new ArgumentOutOfRangeException(nameof(testCase)),
        };
        var result = await StartService().StartAsync(request);
        var conflict = Assert.IsType<DriverTripLifecycleOutcome.Conflict>(result);
        Assert.Equal(testCase switch
        {
            "wrong-trip" or "wrong-reservation" => "assignment-mismatch",
            "wrong-round" => "round-mismatch",
            _ => "version-mismatch",
        }, conflict.Reason);
        AssertSameIntents(before, await Intents(r.DriverId));
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.StartedAt);
    }

    [Fact]
    public async Task StartFailsClosedOnDeniedUnknownUnavailableAndUnboundEvidence()
    {
        var r = await ReservedAsync();
        var before = await Intents(r.DriverId);

        var denied = new StubAuthority { Permission = TripLifecyclePermission.Denied };
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityDenied>(
            await StartService(denied, clock: r.Clock).StartAsync(StartRequest(r)));

        var unknown = new StubAuthority { Permission = TripLifecyclePermission.Unknown };
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityUnknown>(
            await StartService(unknown, clock: r.Clock).StartAsync(StartRequest(r)));

        var unavailable = new StubAuthority { Unavailable = true };
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityUnavailable>(
            await StartService(unavailable, clock: r.Clock).StartAsync(StartRequest(r)));

        var mismatched = new StubAuthority { MismatchCommand = true };
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityUnknown>(
            await StartService(mismatched, clock: r.Clock).StartAsync(StartRequest(r)));

        AssertSameIntents(before, await Intents(r.DriverId));
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.StartedAt);
    }

    [Fact]
    public async Task InvalidCommandsFailBeforeAuthorityAndPersistNothing()
    {
        var r = await ReservedAsync();
        var before = await Intents(r.DriverId);
        var authority = new StubAuthority();
        var invalid = new[]
        {
            StartRequest(r, lineage: new DriverEventLineage(Round + 1, "flow", "start")),
            StartRequest(r, expectedVersion: -1),
            StartRequest(r, source: " "),
            StartRequest(r, operationId: Guid.Empty),
            StartRequest(r, tripId: Guid.Empty),
        };
        foreach (var request in invalid)
        {
            var failure = Assert.IsType<DriverTripLifecycleOutcome.ValidationFailure>(
                await StartService(authority, clock: r.Clock).StartAsync(request));
            Assert.Equal("invalid-lifecycle-command", failure.Reason);
        }
        Assert.Equal(0, authority.Calls);
        AssertSameIntents(before, await Intents(r.DriverId));
        Assert.Equal(1, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);
    }

    [Fact]
    public async Task StartThenReleaseIsNotAPrestartCompensationAndReleaseThenStartIsStale()
    {
        var first = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: first.Clock).StartAsync(StartRequest(first)));
        var onTripRelease = await DriverBuilders.ReleaseService(PgOptions(), first.Clock)
            .ReleaseAsync(DriverBuilders.Release(first.DriverId, first.TripId, first.ReservationId, "cancelled"));
        Assert.Equal("on-trip", Assert.IsType<ReleaseDriverOutcome.NotApplicable>(onTripRelease).Reason);
        var row = await DriverSeed.LoadAsync(PgOptions(), first.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), first.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.StartedAt);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);
        Assert.DoesNotContain(await Intents(first.DriverId), x => x.MessageType == DriverTransitionEvents.ReservationReleased);

        var second = await ReservedAsync();
        Assert.IsType<ReleaseDriverOutcome.Released>(await DriverBuilders.ReleaseService(PgOptions(), second.Clock)
            .ReleaseAsync(DriverBuilders.Release(second.DriverId, second.TripId, second.ReservationId, "rejected")));
        var lateStart = await StartService(clock: second.Clock).StartAsync(StartRequest(second));
        Assert.Equal("assignment-mismatch", Assert.IsType<DriverTripLifecycleOutcome.Conflict>(lateStart).Reason);
        row = await DriverSeed.LoadAsync(PgOptions(), second.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(2, row.Version);
        Assert.DoesNotContain(await Intents(second.DriverId), x => x.MessageType == DriverTransitionEvents.TripStarted);
    }

    [Fact]
    public Task ConcurrentStartAndReleaseLeaveExactlyOneCommittedMutation() =>
        ProveStartAndReleaseOrderingAsync(startWins: true);

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public Task StartAndReleaseForceBothCommitOrderings(bool startWins) =>
        ProveStartAndReleaseOrderingAsync(startWins);

    private async Task ProveStartAndReleaseOrderingAsync(bool startWins)
    {
        for (var run = 0; run < 3; run++)
        {
            var r = await ReservedAsync();
            using var gate = new CommitBarrier();
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(30));
            var winnerOptions = new DbContextOptionsBuilder<DriverDbContext>(PgOptions()).AddInterceptors(gate).Options;
            var application = "start-release-" + Guid.NewGuid().ToString("N");
            var loserOptions = pg.PgOptions(pg.ConnectionString + ";Application Name=" + application);
            var startSvc = StartService(clock: r.Clock, options: startWins ? winnerOptions : loserOptions);
            var releaseSvc = DriverBuilders.ReleaseService(startWins ? loserOptions : winnerOptions, r.Clock);
            var request = StartRequest(r);
            Task<DriverTripLifecycleOutcome>? startTask = null;
            Task<ReleaseDriverOutcome>? releaseTask = null;
            try
            {
                if (startWins) startTask = startSvc.StartAsync(request, gateCts.Token);
                else releaseTask = releaseSvc.ReleaseAsync(DriverBuilders.Release(r.DriverId, r.TripId, r.ReservationId, "expired"), gateCts.Token);
                await gate.Entered.Task.WaitAsync(TimeSpan.FromSeconds(15));
                if (startWins) releaseTask = releaseSvc.ReleaseAsync(DriverBuilders.Release(r.DriverId, r.TripId, r.ReservationId, "expired"), gateCts.Token);
                else startTask = startSvc.StartAsync(request, gateCts.Token);
                await using var probe = new NpgsqlConnection(pg.ConnectionString);
                await probe.OpenAsync(gateCts.Token);
                while (true)
                {
                    await using var command = new NpgsqlCommand("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE application_name = $1 AND cardinality(pg_blocking_pids(pid)) > 0)", probe);
                    command.Parameters.AddWithValue(application);
                    if ((bool)(await command.ExecuteScalarAsync(gateCts.Token))!) break;
                    await Task.Yield();
                }
                Assert.NotNull(startTask);
                Assert.NotNull(releaseTask);
                Assert.False(startTask.IsCompleted);
                Assert.False(releaseTask.IsCompleted);
            }
            finally
            {
                gate.Resume.TrySetResult();
                var pending = new List<Task>();
                if (startTask is not null) pending.Add(startTask);
                if (releaseTask is not null) pending.Add(releaseTask);
                await Task.WhenAll(pending);
            }
            var startOutcome = await startTask!;
            var releaseOutcome = await releaseTask!;
            var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
            Assert.NotNull(row);
            Assert.Equal(2, row.Version);
            var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
            Assert.NotNull(history);
            var intents = await Intents(r.DriverId);

            if (startWins)
            {
                Assert.IsType<DriverTripLifecycleOutcome.Applied>(startOutcome);
                Assert.Equal("on-trip", Assert.IsType<ReleaseDriverOutcome.NotApplicable>(releaseOutcome).Reason);
                Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
                Assert.NotNull(history.StartedAt);
                Assert.Null(history.ReleasedAt);
                Assert.Single(intents, x => x.MessageType == DriverTransitionEvents.TripStarted);
                Assert.DoesNotContain(intents, x => x.MessageType == DriverTransitionEvents.ReservationReleased);
            }
            else
            {
                Assert.Equal("assignment-mismatch",
                    Assert.IsType<DriverTripLifecycleOutcome.Conflict>(startOutcome).Reason);
                Assert.IsType<ReleaseDriverOutcome.Released>(releaseOutcome);
                Assert.Equal(DriverRowStatuses.Available, row.Status);
                Assert.Null(history.StartedAt);
                Assert.NotNull(history.ReleasedAt);
                Assert.Single(intents, x => x.MessageType == DriverTransitionEvents.ReservationReleased);
                Assert.DoesNotContain(intents, x => x.MessageType == DriverTransitionEvents.TripStarted);
            }
        }
    }

    private sealed class CommitBarrier : DbTransactionInterceptor, IDisposable
    {
        public TaskCompletionSource Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<InterceptionResult> TransactionCommittingAsync(DbTransaction transaction,
            TransactionEventData eventData, InterceptionResult result, CancellationToken cancellationToken = default)
        {
            Entered.TrySetResult();
            await Resume.Task.WaitAsync(TimeSpan.FromSeconds(15), cancellationToken);
            return result;
        }
        public void Dispose() => Resume.TrySetResult();
    }

    [Fact]
    public async Task TwoConcurrentSameOperationStartsProduceOneTransitionAndOneReplay()
    {
        for (var run = 0; run < 3; run++)
        {
            var r = await ReservedAsync();
            var operationId = Guid.NewGuid();
            var request = StartRequest(r, operationId: operationId);
            var authorityA = new StubAuthority();
            var authorityB = new StubAuthority();
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));
            var a = StartService(authorityA, clock: r.Clock);
            var b = StartService(authorityB, clock: r.Clock);

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await a.StartAsync(request);
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await b.StartAsync(request);
            });
            var outcomes = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));

            Assert.Single(outcomes, x => x is DriverTripLifecycleOutcome.Applied);
            var replay = Assert.Single(outcomes, x => x is DriverTripLifecycleOutcome.Replay);
            Assert.Equal(2, ((DriverTripLifecycleOutcome.Replay)replay).Version);
            var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
            Assert.Equal(2, row.Version);
            var intents = await Intents(r.DriverId);
            Assert.Single(intents, x => x.MessageType == DriverTransitionEvents.TripStarted);
            Assert.Equal(2, intents.Length);
            Assert.Single(intents, x => x.MessageType == DriverTransitionEvents.TripStarted && x.AggregateVersion == 2);
        }
    }

    [Fact]
    public async Task TwoConcurrentDifferentOperationStartsProduceExactlyOneWinner()
    {
        for (var run = 0; run < 3; run++)
        {
            var r = await ReservedAsync();
            var gate = new StartGate(2);
            using var gateCts = new CancellationTokenSource(TimeSpan.FromSeconds(60));
            var a = StartService(clock: r.Clock);
            var b = StartService(clock: r.Clock);
            var requestA = StartRequest(r);
            var requestB = StartRequest(r);

            var taskA = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await a.StartAsync(requestA);
            });
            var taskB = Task.Run(async () =>
            {
                await gate.WaitAsync(gateCts.Token);
                return await b.StartAsync(requestB);
            });
            var outcomes = await Task.WhenAll(taskA, taskB).WaitAsync(TimeSpan.FromMinutes(2));

            Assert.Single(outcomes, x => x is DriverTripLifecycleOutcome.Applied);
            var conflict = Assert.Single(outcomes, x => x is DriverTripLifecycleOutcome.Conflict);
            Assert.Contains(((DriverTripLifecycleOutcome.Conflict)conflict).Reason,
                new[] { "state-mismatch", "version-mismatch" });
            var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
            Assert.NotNull(row);
            Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
            Assert.Equal(2, row.Version);
            Assert.Single((await Intents(r.DriverId)),
                x => x.MessageType == DriverTransitionEvents.TripStarted);
        }
    }

    [Fact]
    public async Task OperationIdentityReuseOnAnotherTupleOrDriverConflictsAndMintsNothing()
    {
        var r = await ReservedAsync();
        var operationId = Guid.NewGuid();
        var firstRequest = StartRequest(r, operationId: operationId);
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(firstRequest));

        var reused = await StartService(clock: r.Clock).StartAsync(
            StartRequest(r, operationId: operationId, tripId: Guid.NewGuid()));
        Assert.Equal("operation-identity-reused",
            Assert.IsType<DriverTripLifecycleOutcome.Conflict>(reused).Reason);

        var other = "w10-life-other-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedAvailableAsync(PgOptions(), other, 0);
        var otherReservation = Guid.NewGuid();
        var otherTrip = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions())
            .ReserveAsync(new ReserveDriverRequest(other, otherTrip, otherReservation, 0)
            {
                Lineage = new DriverEventLineage(Round, "flow-other", "reserve-other"),
            }));
        var crossDriver = await StartService(clock: r.Clock).StartAsync(new DriverTripLifecycleRequest(
            other, otherTrip, otherReservation, Round, 1, Source, operationId,
            new DriverEventLineage(Round, "start-other", "start-other")));
        Assert.Equal("operation-identity-reused",
            Assert.IsType<DriverTripLifecycleOutcome.Conflict>(crossDriver).Reason);

        var row = await DriverSeed.LoadAsync(PgOptions(), other);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Null((await DriverSeed.LoadHistoryAsync(PgOptions(), otherReservation))!.StartedAt);
    }

    // ---------------------------------------------------------------------
    // Completion
    // ---------------------------------------------------------------------

    [Fact]
    public async Task CompletionClosesExactOnTripHistoryWithoutReleaseEvidenceOrSecondAvailabilityIntent()
    {
        var r = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(StartRequest(r)));
        r.Clock.Advance(TimeSpan.FromMinutes(5));
        var projection = new RecordingProjection();
        var authority = new StubAuthority();
        var request = CompleteRequest(r, 2);

        var outcome = await CompleteService(authority, projection, r.Clock).CompleteAsync(request);

        var applied = Assert.IsType<DriverTripLifecycleOutcome.Applied>(outcome);
        Assert.Equal(3, applied.Version);
        Assert.Equal(1, authority.Calls);
        Assert.Equal((DriverStatus.Available, 3), projection.Calls.Single());

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(3, row.Version);
        Assert.Null(row.ReservationId);
        Assert.Null(row.ReservedTripId);

        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.NotNull(history.StartedAt);
        Assert.Equal(r.Clock.GetUtcNow().UtcDateTime, history.CompletedAt);
        Assert.Equal(3, history.VersionAtCompletion);
        Assert.Equal(2, history.CompletionExpectedVersion);
        Assert.Equal(Source, history.CompletionSource);
        Assert.Equal(request.OperationId, history.CompletionOperationId);
        Assert.True(history.CompletionLineagePresent);
        Assert.Equal(Round, history.CompletionLineageRound);
        Assert.Equal("complete-flow-" + r.DriverId, history.CompletionCorrelationId);
        Assert.Equal("complete-" + r.DriverId, history.CompletionCausationId);
        Assert.Null(history.ReleasedAt);
        Assert.Null(history.ReleaseReason);

        var intents = await Intents(r.DriverId);
        Assert.Equal(3, intents.Length);
        Only(intents, DriverTransitionEvents.Reserved);
        Only(intents, DriverTransitionEvents.TripStarted);
        var completed = Only(intents, DriverTransitionEvents.TripCompleted);
        Assert.Equal(3, completed.AggregateVersion);
        AssertEnvelope(completed, r, 3, "complete-flow-" + r.DriverId, "complete-" + r.DriverId);
        Assert.DoesNotContain(intents, x => x.MessageType == DriverTransitionEvents.Available);

        // Terminal historical completion is never reported as release.
        var release = await DriverBuilders.ReleaseService(PgOptions(), r.Clock)
            .ReleaseAsync(DriverBuilders.Release(r.DriverId, r.TripId, r.ReservationId));
        Assert.Equal("trip-completed", Assert.IsType<ReleaseDriverOutcome.NotApplicable>(release).Reason);
        Assert.Equal(3, (await DriverSeed.LoadAsync(PgOptions(), r.DriverId))!.Version);
        Assert.Equal(3, (await Intents(r.DriverId)).Length);

        var query = await DriverBuilders.QueryService(PgOptions())
            .QueryAsync(DriverBuilders.Query(r.DriverId, r.TripId, r.ReservationId));
        var completedHistory = Assert.IsType<QueryReservationOutcome.HistoricallyCompleted>(query);
        Assert.Equal(r.Clock.GetUtcNow().UtcDateTime, completedHistory.CompletedAt);
        Assert.Equal(3, completedHistory.VersionAtCompletion);
    }

    [Fact]
    public async Task CompletionReplayAndStartReplayNeverDisturbNewerReservationOrHistoricalReceipts()
    {
        var r = await ReservedAsync();
        var startRequest = StartRequest(r);
        var completeRequest = CompleteRequest(r, 2);
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(startRequest));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await CompleteService(clock: r.Clock).CompleteAsync(completeRequest));
        var intentsBefore = await Intents(r.DriverId);

        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), r.Clock)
            .ReserveAsync(new ReserveDriverRequest(r.DriverId, t2, r2, 3)
            {
                Lineage = new DriverEventLineage(Round, "flow-r2", "reserve-r2"),
            }));

        var completeAuthority = new StubAuthority();
        var completeProjection = new RecordingProjection();
        var replayComplete = await CompleteService(completeAuthority, completeProjection, r.Clock)
            .CompleteAsync(completeRequest);
        Assert.Equal(3, Assert.IsType<DriverTripLifecycleOutcome.Replay>(replayComplete).Version);
        Assert.Equal(0, completeAuthority.Calls);
        Assert.Equal((DriverStatus.Reserved, 4), completeProjection.Calls.Single());
        Assert.Equal(intentsBefore.Length + 1, (await Intents(r.DriverId)).Length);

        var replayStart = await StartService(new StubAuthority(), new RecordingProjection(), r.Clock)
            .StartAsync(startRequest);
        Assert.Equal(2, Assert.IsType<DriverTripLifecycleOutcome.Replay>(replayStart).Version);
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(r2, row.ReservationId);
        Assert.Equal(t2, row.ReservedTripId);
        Assert.Equal(4, row.Version);
        Assert.Equal(intentsBefore.Length + 1, (await Intents(r.DriverId)).Length);
    }

    [Fact]
    public async Task CompletionFailsClosedOnWrongTupleRoundVersionStateOrAuthority()
    {
        var r = await ReservedAsync();
        var beforeReserve = await Intents(r.DriverId);

        // Not yet ON_TRIP.
        Assert.Equal("state-mismatch", Assert.IsType<DriverTripLifecycleOutcome.Conflict>(
            await CompleteService(clock: r.Clock).CompleteAsync(CompleteRequest(r, 1))).Reason);

        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(StartRequest(r)));
        var before = await Intents(r.DriverId);

        var cases = new (DriverTripLifecycleRequest Request, string Reason)[]
        {
            (CompleteRequest(r, 2, tripId: Guid.NewGuid()), "assignment-mismatch"),
            (CompleteRequest(r, 2, reservationId: Guid.NewGuid()), "assignment-mismatch"),
            (CompleteRequest(r, 2, round: Round + 1), "round-mismatch"),
            (CompleteRequest(r, 1), "version-mismatch"),
        };
        foreach (var (request, reason) in cases)
        {
            var conflict = Assert.IsType<DriverTripLifecycleOutcome.Conflict>(
                await CompleteService(clock: r.Clock).CompleteAsync(request));
            Assert.Equal(reason, conflict.Reason);
        }

        Assert.IsType<DriverTripLifecycleOutcome.AuthorityDenied>(
            await CompleteService(new StubAuthority { Permission = TripLifecyclePermission.Denied }, clock: r.Clock)
                .CompleteAsync(CompleteRequest(r, 2)));
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityUnknown>(
            await CompleteService(new StubAuthority { Permission = TripLifecyclePermission.Unknown }, clock: r.Clock)
                .CompleteAsync(CompleteRequest(r, 2)));
        Assert.IsType<DriverTripLifecycleOutcome.AuthorityUnavailable>(
            await CompleteService(new StubAuthority { Unavailable = true }, clock: r.Clock)
                .CompleteAsync(CompleteRequest(r, 2)));

        AssertSameIntents(before, await Intents(r.DriverId));
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Null(history.CompletedAt);
        Assert.Equal(1, beforeReserve.Length);
    }

    [Fact]
    public async Task StaleCompletionCannotTouchANewerCurrentAssignment()
    {
        var r = await ReservedAsync();
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(StartRequest(r)));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await CompleteService(clock: r.Clock).CompleteAsync(CompleteRequest(r, 2)));

        var r2 = Guid.NewGuid();
        var t2 = Guid.NewGuid();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(PgOptions(), r.Clock)
            .ReserveAsync(new ReserveDriverRequest(r.DriverId, t2, r2, 3)
            {
                Lineage = new DriverEventLineage(Round, "flow-r2", "reserve-r2"),
            }));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(
            await StartService(clock: r.Clock).StartAsync(new DriverTripLifecycleRequest(
                r.DriverId, t2, r2, Round, 4, Source, Guid.NewGuid(),
                new DriverEventLineage(Round, "start-r2", "start-r2"))));
        var before = await Intents(r.DriverId);

        var stale = await CompleteService(clock: r.Clock).CompleteAsync(CompleteRequest(r, 2));
        Assert.Equal("assignment-mismatch",
            Assert.IsType<DriverTripLifecycleOutcome.Conflict>(stale).Reason);
        AssertSameIntents(before, await Intents(r.DriverId));
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(r2, row.ReservationId);
        Assert.Equal(t2, row.ReservedTripId);
        Assert.Equal(5, row.Version);
    }

    // ---------------------------------------------------------------------
    // Durability, response loss and rollback
    // ---------------------------------------------------------------------

    [Fact]
    public async Task LostStartAndCompletionResponsesReconcileFromDurableState()
    {
        var r = await ReservedAsync();
        var lose = new DbContextOptionsBuilder<DriverDbContext>(PgOptions())
            .AddInterceptors(new LoseCommit()).Options;
        var startRequest = StartRequest(r);
        var completeRequest = CompleteRequest(r, 2);

        var lostStart = await StartService(clock: r.Clock, options: lose).StartAsync(startRequest);
        Assert.IsType<DriverTripLifecycleOutcome.DependencyUnavailable>(lostStart);
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);
        Assert.NotNull((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.StartedAt);
        var startIntent = Only(await Intents(r.DriverId), DriverTransitionEvents.TripStarted);

        var startReplay = await StartService(clock: r.Clock).StartAsync(startRequest);
        Assert.Equal(2, Assert.IsType<DriverTripLifecycleOutcome.Replay>(startReplay).Version);
        Assert.Equal(startIntent.MessageId, Only(await Intents(r.DriverId), DriverTransitionEvents.TripStarted).MessageId);
        Assert.Equal(startIntent.EnvelopeJson,
            Only(await Intents(r.DriverId), DriverTransitionEvents.TripStarted).EnvelopeJson);

        var lostComplete = await CompleteService(clock: r.Clock, options: lose)
            .CompleteAsync(completeRequest);
        Assert.IsType<DriverTripLifecycleOutcome.DependencyUnavailable>(lostComplete);
        row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(3, row.Version);
        Assert.NotNull((await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId))!.CompletedAt);
        var completeIntent = Only(await Intents(r.DriverId), DriverTransitionEvents.TripCompleted);

        var completeReplay = await CompleteService(clock: r.Clock).CompleteAsync(completeRequest);
        Assert.Equal(3, Assert.IsType<DriverTripLifecycleOutcome.Replay>(completeReplay).Version);
        Assert.Equal(completeIntent.MessageId,
            Only(await Intents(r.DriverId), DriverTransitionEvents.TripCompleted).MessageId);
        Assert.Equal(completeIntent.EnvelopeJson,
            Only(await Intents(r.DriverId), DriverTransitionEvents.TripCompleted).EnvelopeJson);
        Assert.Equal(3, (await Intents(r.DriverId)).Length);
    }

    [Fact]
    public async Task ProjectionFailureCannotUndoOrConvertACommittedLifecycleTransition()
    {
        var r = await ReservedAsync();
        var projection = new RecordingProjection { Throw = true };
        var started = await StartService(projection: projection, clock: r.Clock).StartAsync(StartRequest(r));
        var appliedStart = Assert.IsType<DriverTripLifecycleOutcome.Applied>(started);
        Assert.Equal(ReservationProjectionResult.Degraded, appliedStart.Projection.Result);
        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(2, row.Version);

        var completed = await CompleteService(projection: projection, clock: r.Clock)
            .CompleteAsync(CompleteRequest(r, 2));
        var appliedComplete = Assert.IsType<DriverTripLifecycleOutcome.Applied>(completed);
        Assert.Equal(ReservationProjectionResult.Degraded, appliedComplete.Projection.Result);
        row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(3, row.Version);
        Assert.Equal(3, (await Intents(r.DriverId)).Length);
    }

    [Fact]
    public async Task OutboxFailureRollsBackTheWholeLifecycleTransition()
    {
        var r = await ReservedAsync();
        var failing = new DbContextOptionsBuilder<DriverDbContext>(PgOptions())
            .AddInterceptors(new FailOutboxSave()).Options;
        await Assert.ThrowsAsync<InvalidOperationException>(
            () => StartService(clock: r.Clock, options: failing).StartAsync(StartRequest(r)));

        var row = await DriverSeed.LoadAsync(PgOptions(), r.DriverId);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Equal(r.ReservationId, row.ReservationId);
        var history = await DriverSeed.LoadHistoryAsync(PgOptions(), r.ReservationId);
        Assert.NotNull(history);
        Assert.Null(history.StartedAt);
        Assert.Single(await Intents(r.DriverId));
        Assert.DoesNotContain(await Intents(r.DriverId), x => x.MessageType == DriverTransitionEvents.TripStarted);
    }

    [Fact]
    public async Task LifecycleDowngradeRefusesToEraseDurableReceipts()
    {
        var cs = new NpgsqlConnectionStringBuilder(pg.ConnectionString)
        {
            Database = "w10_mig_" + Guid.NewGuid().ToString("N"),
        };
        await using (var admin = new NpgsqlConnection(pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var create = new NpgsqlCommand($"CREATE DATABASE \"{cs.Database}\"", admin);
            await create.ExecuteNonQueryAsync();
        }
        var options = pg.PgOptions(cs.ConnectionString);
        await using (var db = new DriverDbContext(options))
            await db.Database.MigrateAsync();
        var driverId = "w10-mig-" + Guid.NewGuid().ToString("N");
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var clock = DriverBuilders.Clock();
        await DriverSeed.SeedAvailableAsync(options, driverId, 0);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(options, clock)
            .ReserveAsync(new ReserveDriverRequest(driverId, tripId, reservationId, 0)
            {
                Lineage = new DriverEventLineage(Round, "flow-mig", "reserve-mig"),
            }));
        Assert.IsType<DriverTripLifecycleOutcome.Applied>(await new MarkTripStartedService(
                options, clock, DriverBuilders.DeferredProjection(), new StubAuthority())
            .StartAsync(new DriverTripLifecycleRequest(driverId, tripId, reservationId, Round, 1,
                Source, Guid.NewGuid(), new DriverEventLineage(Round, "flow-mig", "start-mig"))));

        var error = await Assert.ThrowsAsync<PostgresException>(async () =>
        {
            await using var db = new DriverDbContext(options);
            await db.GetService<IMigrator>().MigrateAsync("20261022020721_AddDriverOutbox");
        });
        Assert.Equal(PostgresErrorCodes.RaiseException, error.SqlState);
        Assert.Contains("Lifecycle evidence requires retained expanded schema", error.MessageText);

        await using var probe = new DriverDbContext(options);
        // The refused downgrade still dropped the profile columns (their Down
        // commits before the lifecycle guard fires); project only the asserted
        // columns so the probe works at the post-guard schema.
        var row = await probe.Drivers.AsNoTracking().Where(x => x.DriverId == driverId)
            .Select(d => new { d.Status, d.Version }).SingleAsync();
        Assert.Equal("ON_TRIP", row.Status);
        Assert.Equal(2, row.Version);
        Assert.NotNull(await probe.ReservationHistory.AsNoTracking()
            .Where(x => x.ReservationId == reservationId).Select(h => h.StartedAt).SingleAsync());
        Assert.Contains("20261023090000_AddDriverTripLifecycle",
            await probe.Database.GetAppliedMigrationsAsync());
    }

    // ---------------------------------------------------------------------
    // Test seams
    // ---------------------------------------------------------------------

    private sealed class StubAuthority : ITripLifecycleAuthority
    {
        public TripLifecyclePermission Permission { get; init; } = TripLifecyclePermission.Granted;
        public bool Unavailable { get; init; }
        public bool MismatchCommand { get; init; }
        public int Calls;

        public Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation,
            DriverTripLifecycleRequest command, CancellationToken ct)
        {
            Interlocked.Increment(ref Calls);
            if (Unavailable) throw new TripLifecycleAuthorityUnavailableException("trip authority unavailable");
            var evidenceCommand = MismatchCommand
                ? command with { ExpectedVersion = command.ExpectedVersion + 1 }
                : command;
            return Task.FromResult(new TripLifecycleEvidence(Permission, operation, evidenceCommand));
        }
    }

    private sealed class RecordingProjection : IDriverReservationProjection
    {
        private readonly ConcurrentQueue<(DriverStatus Status, int Version)> _calls = new();
        public bool Throw { get; init; }
        public IReadOnlyCollection<(DriverStatus Status, int Version)> Calls => _calls;

        public Task<ReservationProjectionOutcome> RefreshAsync(string driverId, DriverStatus status,
            int version, CancellationToken ct = default)
        {
            _calls.Enqueue((status, version));
            if (Throw) throw new InvalidOperationException("injected projection outage");
            return Task.FromResult(new ReservationProjectionOutcome(ReservationProjectionResult.Applied, "test"));
        }
    }

    private sealed class LoseCommit : DbTransactionInterceptor
    {
        public override Task TransactionCommittedAsync(DbTransaction transaction,
            TransactionEndEventData data, CancellationToken ct = default) =>
            throw new NpgsqlException("Lost acknowledgment", new IOException());
    }

    private sealed class FailOutboxSave : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(DbContextEventData data,
            InterceptionResult<int> result, CancellationToken ct = default) =>
            throw new InvalidOperationException("Injected outbox failure");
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
