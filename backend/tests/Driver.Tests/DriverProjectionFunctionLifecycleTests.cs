// Function lifecycle proof (B-W04-06, §43): load-once, idempotent ensure,
// restore-after-restart, bounded missing-function recovery, and safe failure
// on an unexpected incompatible library (never a blind REPLACE).
using Driver.Domain;
using Driver.Infrastructure;
using StackExchange.Redis;
using Testcontainers.Redis;

namespace Driver.Tests;

[Collection("redis")]
public sealed class DriverProjectionFunctionLifecycleTests
{
    private readonly RedisTestHost _host;

    public DriverProjectionFunctionLifecycleTests(RedisTestHost host) => _host = host;

    private static LocationSample Sample(string msg, string sess, long seq, string at) => new(
        msg, sess, seq,
        DateTime.Parse(at, null, System.Globalization.DateTimeStyles.RoundtripKind),
        10.762622, 106.660172, 5);

    private async Task<bool> LibraryPresentAsync(IDatabase db)
    {
        var list = await db.ExecuteAsync("FUNCTION", "LIST",
            "LIBRARYNAME", RedisProjectionFunction.LibraryName);
        return ((RedisResult[])list!).Length != 0;
    }

    // F1: fresh Redis (library absent) → load → FCALL succeeds.
    [Fact]
    public async Task F1_FreshRedis_LoadThenCall()
    {
        await using var container = new RedisBuilder("redis:8.10.2").Build();
        await container.StartAsync();
        using var mux = await RedisTestHost.ConnectAsync(container);
        var db = mux.GetDatabase();
        var updater = new DriverProjectionUpdater(mux, new DriverProjectionRedisOptions());

        Assert.False(await LibraryPresentAsync(db));
        Assert.True(await updater.EnsureFunctionAsync());
        Assert.True(await LibraryPresentAsync(db));

        var outcome = await updater.UpdateAsync(
            "d-f1", DriverStatus.Available, 1,
            Sample("m1", "s1", 1, "2026-10-08T10:01:00.0000000Z"));
        Assert.Equal(ProjectionResult.Applied, outcome.Result);
    }

    // F2: compatible library already present → no destructive reload, still works.
    [Fact]
    public async Task F2_AlreadyPresent_NoReloadStillWorks()
    {
        await _host.FlushAsync();
        Assert.False(await _host.Updater.EnsureFunctionAsync()); // already present
        var outcome = await _host.Updater.UpdateAsync(
            "d-f2", DriverStatus.Available, 1,
            Sample("m1", "s1", 1, "2026-10-08T10:01:00.0000000Z"));
        Assert.Equal(ProjectionResult.Applied, outcome.Result);
    }

    // F3: fresh Redis after restart (new container) → loader restores function.
    [Fact]
    public async Task F3_RestartedRedis_LoaderRestores()
    {
        await using var container = new RedisBuilder("redis:8.10.2").Build();
        await container.StartAsync();
        using var mux = await RedisTestHost.ConnectAsync(container);
        var updater = new DriverProjectionUpdater(mux, new DriverProjectionRedisOptions());

        // First projection triggers bounded ensure→load→retry recovery.
        var outcome = await updater.UpdateAsync(
            "d-f3", DriverStatus.Available, 1,
            Sample("m1", "s1", 1, "2026-10-08T10:01:00.0000000Z"));
        Assert.Equal(ProjectionResult.Applied, outcome.Result);
    }

    // F4: expected function missing (evicted) → bounded recovery, then Applied.
    [Fact]
    public async Task F4_MissingFunction_BoundedRecovery()
    {
        await _host.FlushAsync();
        await _host.Db.ExecuteAsync("FUNCTION", "FLUSH");
        Assert.False(await LibraryPresentAsync(_host.Db));

        var outcome = await _host.Updater.UpdateAsync(
            "d-f4", DriverStatus.Available, 1,
            Sample("m1", "s1", 1, "2026-10-08T10:01:00.0000000Z"));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        Assert.True(await LibraryPresentAsync(_host.Db));
    }

    // F5: unexpected incompatible library under our name → safe failure,
    // no arbitrary REPLACE; the foreign library is left intact.
    [Fact]
    public async Task F5_ForeignLibrary_NoReplaceSafeFailure()
    {
        await _host.FlushAsync();
        await _host.Db.ExecuteAsync("FUNCTION", "FLUSH");
        var foreign =
            $"#!lua name={RedisProjectionFunction.LibraryName}\n" +
            "redis.register_function('other_fn', function(keys, args) return 'foreign' end)";
        await _host.Db.ExecuteAsync("FUNCTION", "LOAD", foreign);

        var outcome = await _host.Updater.UpdateAsync(
            "d-f5", DriverStatus.Available, 1,
            Sample("m1", "s1", 1, "2026-10-08T10:01:00.0000000Z"));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        // Foreign library untouched: still listed, still callable, no projection written.
        Assert.True(await LibraryPresentAsync(_host.Db));
        var foreignResult = await _host.Db.ExecuteAsync("FCALL", "other_fn", 0);
        Assert.Equal("foreign", (string?)foreignResult);
        Assert.False(await _host.Db.KeyExistsAsync(RedisProjectionFunction.MetaKey("d-f5")));

        // Restore the expected library for the rest of the suite.
        await _host.Db.ExecuteAsync("FUNCTION", "FLUSH");
        Assert.True(await _host.Updater.EnsureFunctionAsync());
    }
}
