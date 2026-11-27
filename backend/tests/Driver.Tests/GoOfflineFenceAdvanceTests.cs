using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;
/// <summary>
/// W7-RR-02 real-PostgreSQL/Redis regression (B-W07 repair): a newer
/// authenticated same-session GoOffline received while the Driver is already
/// OFFLINE advances the durable command fence under the held row lock without
/// a second lifecycle transition, so a delayed lower-sequence GoOnline can
/// never resurrect the row. Reservation identity, Redis membership and the
/// legacy recovery rules must stay untouched.
/// </summary>
[Collection(DriverPostgresCollection.Name)]
public sealed class GoOfflineFenceAdvanceTests : IAsyncLifetime
{
    private readonly DriverPostgresFixture _pg;
    private readonly RedisTestHost _redis = new();

    public GoOfflineFenceAdvanceTests(DriverPostgresFixture pg) => _pg = pg;

    public Task InitializeAsync() => _redis.InitializeAsync();

    public Task DisposeAsync() => _redis.DisposeAsync();

    private static DriverLifecycleCommand OfflineCommand(
        string driverId, string session, long sequence, string messageId) =>
        new(driverId, session, sequence, messageId);

    private static LocationSample OnlineSample(
        string session, long sequence, string messageId, DateTime capturedAt) => new(
        messageId, session, sequence, capturedAt, 10.762622, 106.660172, 5);

    private GoOnlineService OnlineService(DbContextOptions<DriverDbContext> options) =>
        new(options, DriverBuilders.Clock(), _redis.Updater);

    private GoOfflineService OfflineService(DbContextOptions<DriverDbContext> options) =>
        new(options, DriverBuilders.Clock(), new RedisDriverReservationProjection(_redis.Updater, options));

    private static async Task SeedOfflineWithCompleteFenceAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        int version,
        string session,
        long sequence,
        string messageId)
    {
        await DriverSeed.SeedOfflineAsync(options, driverId, version);
        await using var db = new DriverDbContext(options);
        await db.Database.ExecuteSqlRawAsync(
            "UPDATE drivers SET lifecycle_session_id = {0}, lifecycle_sequence_no = {1}, " +
            "lifecycle_message_id = {2}, lifecycle_captured_at = {3}, lifecycle_command = 'GO_OFFLINE' " +
            "WHERE driver_id = {4}",
            session, sequence, messageId, DriverBuilders.T0.UtcDateTime, driverId);
    }

    private Task<bool> InGeoAsync(string driverId) => _redis.Db
        .SortedSetScoreAsync(_redis.GeoKey, driverId)
        .ContinueWith(task => task.Result.HasValue);

    [Fact]
    public async Task FourCommandTrace_NewerAlreadyOfflineAdvancesFence_DeadGoOnlineRejected()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-fence-{Guid.NewGuid():N}";
        const string session = "s1";

        // Command 1: legacy recovery GoOnline s1/seq1 (absent W4 fence) →
        // AVAILABLE with the fence bound to s1.
        await DriverSeed.SeedOfflineAsync(options, id, 0);
        var online = await OnlineService(options).GoOnlineAsync(new GoOnlineRequest(
            id, OnlineSample(session, 1, "on-1", DriverBuilders.T0.AddSeconds(-45).UtcDateTime)));

        Assert.IsType<GoOnlineOutcome.WentOnline>(online);
        var availableRow = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(availableRow);
        Assert.Equal(DriverRowStatuses.Available, availableRow!.Status);
        Assert.Equal(1, availableRow.Version);
        Assert.Equal(session, availableRow.LifecycleSessionId);
        Assert.Equal(1L, availableRow.LifecycleSequenceNo);
        Assert.Equal("on-1", availableRow.LifecycleMessageId);
        Assert.Equal("GO_ONLINE", availableRow.LifecycleCommand);
        Assert.Equal("AVAILABLE", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "derivedStatus"));
        Assert.Equal("1", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "aggregateVersion"));
        Assert.True(await InGeoAsync(id));

        // Command 2: GoOffline s1/seq2 → OFFLINE, fence advances with one increment.
        var offline = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 2, "off-2"));

        Assert.IsType<GoOfflineOutcome.WentOffline>(offline);
        var offlineRow = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(offlineRow);
        Assert.Equal(DriverRowStatuses.Offline, offlineRow!.Status);
        Assert.Equal(2, offlineRow.Version);
        Assert.Equal(2L, offlineRow.LifecycleSequenceNo);
        Assert.Equal("off-2", offlineRow.LifecycleMessageId);
        Assert.Equal("OFFLINE", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "derivedStatus"));
        Assert.Equal("2", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "aggregateVersion"));
        Assert.False(await InGeoAsync(id));

        // Command 3: newer already-OFFLINE GoOffline s1/seq10 → already gone,
        // but the durable fence must advance without a version or status change.
        var advanced = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10"));

        Assert.IsType<GoOfflineOutcome.AlreadyOffline>(advanced);
        var advancedRow = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(advancedRow);
        Assert.Equal(DriverRowStatuses.Offline, advancedRow!.Status);
        Assert.Equal(2, advancedRow.Version); // version unchanged from the OFFLINE commit
        Assert.Equal(session, advancedRow.LifecycleSessionId);
        Assert.Equal(10L, advancedRow.LifecycleSequenceNo);
        Assert.Equal("off-10", advancedRow.LifecycleMessageId);
        Assert.Equal("GO_OFFLINE", advancedRow.LifecycleCommand);
        Assert.Null(advancedRow.ReservationId); // reservation identity untouched
        Assert.Equal("OFFLINE", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "derivedStatus"));
        Assert.Equal("2", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "aggregateVersion"));
        Assert.False(await InGeoAsync(id)); // Redis never becomes eligible again

        // Command 4: delayed same-session GoOnline s1/seq3 with a fresh fix →
        // below the persisted fence, must not reactivate PostgreSQL or Redis.
        var stale = await OnlineService(options).GoOnlineAsync(new GoOnlineRequest(
            id, OnlineSample(session, 3, "late-3", DriverBuilders.T0.AddSeconds(-45).UtcDateTime)));

        Assert.IsType<GoOnlineOutcome.StaleCommand>(stale);
        var afterRow = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(afterRow);
        Assert.Equal(DriverRowStatuses.Offline, afterRow!.Status);
        Assert.Equal(2, afterRow.Version);
        Assert.Equal(10L, afterRow.LifecycleSequenceNo);
        Assert.Equal("off-10", afterRow.LifecycleMessageId);
        Assert.Null(afterRow.ReservationId);
        Assert.Equal("OFFLINE", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "derivedStatus"));
        Assert.Equal("2", await _redis.Db.HashGetAsync(_redis.MetaKey(id), "aggregateVersion"));
        Assert.False(await InGeoAsync(id));
    }

    [Fact]
    public async Task ConcurrentNewerCommands_AdvanceMonotonically_UnderRowLock()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-race-{Guid.NewGuid():N}";
        const string session = "s1";

        await SeedOfflineWithCompleteFenceAsync(options, id, 2, session, 2, "off-2");

        var newer = Task.WhenAll(
            OfflineService(options).GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10")),
            OfflineService(options).GoOfflineCurrentAsync(OfflineCommand(id, session, 11, "off-11")));

        var outcomes = await newer;
        foreach (var outcome in outcomes)
        {
            // Legal loser typing: SameCommand racing is AlreadyOffline or
            // StaleCommand; it is never a fabricated success state change.
            Assert.True(
                outcome is GoOfflineOutcome.AlreadyOffline or GoOfflineOutcome.StaleCommand,
                $"Unexpected outcome {outcome.GetType().Name} in concurrent fence advance race.");
        }

        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row!.Status);
        Assert.Equal(2, row.Version); // no aggregate mutation from the fence race
        Assert.Equal(11L, row.LifecycleSequenceNo); // monotone: the strongest command survives
        Assert.Null(row.ReservationId);
    }

    [Fact]
    public async Task ExactReplayOfAdvancedFence_IsIdempotent_NoSecondWrite()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-replay-{Guid.NewGuid():N}";
        const string session = "s1";

        await SeedOfflineWithCompleteFenceAsync(options, id, 2, session, 10, "off-10");

        var first = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10"));
        Assert.IsType<GoOfflineOutcome.AlreadyOffline>(first);

        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(10L, row!.LifecycleSequenceNo);
        Assert.Equal("off-10", row.LifecycleMessageId);
        var capturedAtBefore = row.LifecycleCapturedAt;

        var second = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10"));
        Assert.IsType<GoOfflineOutcome.AlreadyOffline>(second);

        var replayed = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(replayed);
        Assert.Equal(2, replayed!.Version);
        Assert.Equal(10L, replayed.LifecycleSequenceNo);
        Assert.Equal("off-10", replayed.LifecycleMessageId);
        Assert.Equal(capturedAtBefore, replayed.LifecycleCapturedAt); // bytes-identical: no write
    }

    [Fact]
    public async Task SameSequenceDifferentMessageId_IsRejectedAsStale()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-conflict-{Guid.NewGuid():N}";
        const string session = "s1";

        await SeedOfflineWithCompleteFenceAsync(options, id, 2, session, 10, "off-10");

        var outcome = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10-conflict"));

        var stale = Assert.IsType<GoOfflineOutcome.StaleCommand>(outcome);
        Assert.Equal("lifecycle-command-stale", stale.Reason);

        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(2, row!.Version);
        Assert.Equal(10L, row.LifecycleSequenceNo);
        Assert.Equal("off-10", row.LifecycleMessageId);
    }

    [Fact]
    public async Task CrossSessionAlreadyOffline_IsRejectedAndFenceUntouched()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-cross-{Guid.NewGuid():N}";
        const string session = "s1";

        await SeedOfflineWithCompleteFenceAsync(options, id, 2, session, 10, "off-10");

        var outcome = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, "other-session", 10, "off-10"));

        var stale = Assert.IsType<GoOfflineOutcome.StaleCommand>(outcome);
        Assert.Equal("lifecycle-command-stale", stale.Reason);

        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(2, row!.Version);
        Assert.Equal(session, row.LifecycleSessionId);
        Assert.Equal(10L, row.LifecycleSequenceNo);
        Assert.Equal("off-10", row.LifecycleMessageId);
    }

    [Fact]
    public async Task LegacyOfflineRowWithoutFence_DoesNotBootstrapFence_AndLegacyGoOnlineRecovers()
    {
        await _redis.FlushAsync();
        var options = _pg.PgOptions();
        var id = $"rr02-legacy-{Guid.NewGuid():N}";
        const string session = "s1";

        // W4 physical shape: OFFLINE row with the complete lifecycle tuple NULL.
        await DriverSeed.SeedOfflineAsync(options, id, 4);

        var outcome = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10"));

        Assert.IsType<GoOfflineOutcome.AlreadyOffline>(outcome);
        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(4, row!.Version);
        Assert.Null(row.LifecycleSessionId); // no invented bootstrap on the OFFLINE branch
        Assert.Null(row.LifecycleSequenceNo);
        Assert.Null(row.LifecycleMessageId);
        Assert.Null(row.LifecycleCommand);

        // Legacy recovery rule preserved: an absent fence accepts GoOnline.
        var online = await OnlineService(options).GoOnlineAsync(new GoOnlineRequest(
            id, OnlineSample(session, 7, "legacy-on", DriverBuilders.T0.AddSeconds(-45).UtcDateTime)));

        Assert.IsType<GoOnlineOutcome.WentOnline>(online);
        var recovered = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(recovered);
        Assert.Equal(DriverRowStatuses.Available, recovered!.Status);
        Assert.Equal(5, recovered.Version);
        Assert.Equal(session, recovered.LifecycleSessionId);
        Assert.Equal(7L, recovered.LifecycleSequenceNo);
    }

    [Fact]
    public async Task LegacyReservedRow_NewerSameSessionGoOffline_DoesNotReleaseOrWriteFence()
    {
        var options = _pg.PgOptions();
        var id = $"rr02-reserved-{Guid.NewGuid():N}";
        var reservationId = Guid.NewGuid();
        var tripId = Guid.NewGuid();
        const string session = "s1";

        await DriverSeed.SeedReservedAsync(options, id, 3, reservationId, tripId);

        var outcome = await OfflineService(options)
            .GoOfflineCurrentAsync(OfflineCommand(id, session, 10, "off-10"));

        var notAvailable = Assert.IsType<GoOfflineOutcome.NotAvailable>(outcome);
        Assert.Equal("RESERVED", notAvailable.Reason);

        var row = await DriverSeed.LoadAsync(options, id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row!.Status);
        Assert.Equal(3, row.Version);
        Assert.Equal(reservationId, row.ReservationId);
        Assert.Equal(tripId, row.ReservedTripId);
        Assert.Null(row.LifecycleSessionId); // no lifecycle write on a non-AVAILABLE row
        Assert.Null(row.LifecycleSequenceNo);

        var history = await DriverSeed.LoadHistoryAsync(options, reservationId);
        Assert.NotNull(history);
        Assert.Null(history!.ReleasedAt); // no reservation release
    }

    // A partial lifecycle tuple cannot be staged through real SQL:
    // CK_drivers_lifecycle_fence_shape physically enforces the all-or-nothing
    // fence shape, so a corrupted partial fence is not a reachable physical
    // state. The service-level partial-fence rejection (GoOffline/GoOnline)
    // stays as defense-in-depth; the schema-level guard is asserted by
    // DriverMigrationTests via the CK_drivers_lifecycle_fence_shape check.

    [Fact]
    public async Task ConnectionLostDuringFenceCommit_IsUnknownCommit_NotConclusiveRollback()
    {
        var database = "driverfence" + Guid.NewGuid().ToString("N")[..12];
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var create = new NpgsqlCommand($"CREATE DATABASE \"{database}\"", admin);
            await create.ExecuteNonQueryAsync();
        }

        var baseConnection = new NpgsqlConnectionStringBuilder(_pg.ConnectionString)
        {
            Database = database,
        }.ConnectionString;
        var options = _pg.PgOptions(baseConnection + ";Application Name=driver-commit-ambiguity");
        await using (var db = new DriverDbContext(options))
            await db.Database.MigrateAsync();
        await SeedOfflineWithCompleteFenceAsync(options, "rr02-fence-amt", 2, "s1", 2, "off-2");

        await using (var setup = new NpgsqlConnection(baseConnection))
        {
            await setup.OpenAsync();
            await using var command = new NpgsqlCommand(
                "CREATE FUNCTION test_pause_commit() RETURNS trigger LANGUAGE plpgsql AS " +
                "$$ BEGIN PERFORM pg_sleep(10); RETURN NULL; END; $$; " +
                "CREATE CONSTRAINT TRIGGER test_pause_commit_trigger AFTER UPDATE ON drivers " +
                "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_pause_commit();", setup);
            await command.ExecuteNonQueryAsync();
        }

        var service = OfflineService(options);
        var operation = service.GoOfflineCurrentAsync(
            OfflineCommand("rr02-fence-amt", "s1", 10, "off-10"));
        var pid = await CommitOutcomeAmbiguityTests.WaitForCommitBackendAsync(
            baseConnection, TimeSpan.FromSeconds(30));

        await using (var killer = new NpgsqlConnection(baseConnection))
        {
            await killer.OpenAsync();
            await using var terminate = new NpgsqlCommand("SELECT pg_terminate_backend($1)", killer);
            terminate.Parameters.AddWithValue(pid);
            Assert.True((bool)(await terminate.ExecuteScalarAsync())!);
        }

        var outcome = await operation.WaitAsync(TimeSpan.FromSeconds(30));
        Assert.IsType<GoOfflineOutcome.CommitOutcomeUnknown>(outcome);
    }
}
