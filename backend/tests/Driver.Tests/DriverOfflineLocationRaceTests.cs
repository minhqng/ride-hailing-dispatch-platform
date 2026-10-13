// F-02 offline/location linearization proof (real Redis).
// Proves the atomic function distinguishes eligible location apply from
// offline-rejected location without a post-FCALL recheck.
using Driver.Domain;
using Driver.Infrastructure;

namespace Driver.Tests;

[Collection("redis")]
public sealed class DriverOfflineLocationRaceTests
{
    private readonly RedisTestHost _host;

    public DriverOfflineLocationRaceTests(RedisTestHost host) => _host = host;

    private const double Lat = 10.762622;
    private const double Lon = 106.660172;
    private const string T0 = "2026-10-08T10:00:00.0000000Z";
    private const string T1 = "2026-10-08T10:01:00.0000000Z";
    private const string T2 = "2026-10-08T10:02:00.0000000Z";
    private const string T3 = "2026-10-08T10:03:00.0000000Z";

    private static LocationSample Sample(
        string msg, string sess, long seq, string at,
        double lat = Lat, double lon = Lon) => new(
        msg, sess, seq,
        DateTime.Parse(at, null, System.Globalization.DateTimeStyles.RoundtripKind),
        lat, lon, 5);

    private async Task<Dictionary<string, string>> MetaAsync(string driverId)
    {
        var entries = await _host.Db.HashGetAllAsync(_host.MetaKey(driverId));
        return entries.ToDictionary(e => (string)e.Name!, e => (string)e.Value!);
    }

    private Task<bool> InGeoAsync(string driverId) =>
        _host.Db.SortedSetScoreAsync(_host.GeoKey, driverId)
            .ContinueWith(t => t.Result.HasValue);

    // Case A: GoOffline commits first → later location cannot be APPLIED, GEO absent,
    // no metadata advance.
    [Fact]
    public async Task CaseA_OfflineFirst_LaterLocationRejected_NoGeoNoMetadataAdvance()
    {
        await _host.FlushAsync();
        var id = "d-race-a-" + Guid.NewGuid().ToString("N")[..8];

        var online = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m1", "s1", 10, T0));
        Assert.Equal(ProjectionResult.Applied, online.Result);
        Assert.True(await InGeoAsync(id));

        var offline = await _host.Updater.UpdateAsync(id, DriverStatus.Offline, 2, Sample("m2", "s1", 11, T1));
        Assert.Equal(ProjectionResult.Applied, offline.Result);
        Assert.False(await InGeoAsync(id));
        var metaBefore = await MetaAsync(id);
        Assert.Equal("OFFLINE", metaBefore["derivedStatus"]);
        Assert.Equal("2", metaBefore["aggregateVersion"]);

        // Later location with same version v1 (read before offline) and newer freshness.
        var late = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m3", "s1", 12, T2));
        Assert.Equal(ProjectionResult.RejectedNotAvailable, late.Result);
        Assert.False(await InGeoAsync(id));

        var metaAfter = await MetaAsync(id);
        Assert.Equal("OFFLINE", metaAfter["derivedStatus"]);
        Assert.Equal("2", metaAfter["aggregateVersion"]);
        // No metadata advance while OFFLINE.
        Assert.Equal(metaBefore["capturedAt"], metaAfter["capturedAt"]);
        Assert.Equal(metaBefore["sequenceNo"], metaAfter["sequenceNo"]);
        Assert.Equal(metaBefore["deviceSessionId"], metaAfter["deviceSessionId"]);
    }

    // Case B: Location commits first → GoOffline afterward. Location result reflects
    // true ordering (APPLIED), final GEO absent.
    [Fact]
    public async Task CaseB_LocationFirst_ThenOffline_LocationApplied_FinalGeoAbsent()
    {
        await _host.FlushAsync();
        var id = "d-race-b-" + Guid.NewGuid().ToString("N")[..8];

        await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m1", "s1", 10, T0));
        var loc = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m2", "s1", 11, T1));
        Assert.Equal(ProjectionResult.Applied, loc.Result);
        Assert.True(await InGeoAsync(id));

        var offline = await _host.Updater.UpdateAsync(id, DriverStatus.Offline, 2, Sample("m3", "s1", 12, T2));
        Assert.Equal(ProjectionResult.Applied, offline.Result);
        Assert.False(await InGeoAsync(id));

        var meta = await MetaAsync(id);
        Assert.Equal("OFFLINE", meta["derivedStatus"]);
        Assert.Equal("2", meta["aggregateVersion"]);
    }

    // Case C: Stale location after offline → no status/version regression, GEO absent.
    [Fact]
    public async Task CaseC_StaleLocationAfterOffline_NoRegression()
    {
        await _host.FlushAsync();
        var id = "d-race-c-" + Guid.NewGuid().ToString("N")[..8];

        await _host.Updater.UpdateAsync(id, DriverStatus.Available, 5, Sample("m1", "s1", 20, T1));
        await _host.Updater.UpdateAsync(id, DriverStatus.Offline, 6, Sample("m2", "s1", 21, T2));
        Assert.False(await InGeoAsync(id));

        // Stale: older version, older seq, older timestamp.
        var stale = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 5, Sample("m3", "s1", 19, T0));
        Assert.Equal(ProjectionResult.IgnoredAsStale, stale.Result);
        var meta = await MetaAsync(id);
        Assert.Equal("OFFLINE", meta["derivedStatus"]);
        Assert.Equal("6", meta["aggregateVersion"]);
        Assert.False(await InGeoAsync(id));
    }

    // Case D: Duplicate and same-session replay preserve canonical semantics.
    [Fact]
    public async Task CaseD_DuplicateReplay_Preserved()
    {
        await _host.FlushAsync();
        var id = "d-race-d-" + Guid.NewGuid().ToString("N")[..8];

        await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m1", "s1", 10, T0));
        var first = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m2", "s1", 11, T1));
        Assert.Equal(ProjectionResult.Applied, first.Result);

        // Exact replay: same session, same seq, same timestamp → stale.
        var replay = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m2", "s1", 11, T1));
        Assert.Equal(ProjectionResult.IgnoredAsStale, replay.Result);
        Assert.True(await InGeoAsync(id));

        // Duplicate after offline → still ignored (not applied), GEO absent.
        await _host.Updater.UpdateAsync(id, DriverStatus.Offline, 2, Sample("m3", "s1", 12, T2));
        var dupAfterOffline = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 1, Sample("m2", "s1", 11, T1));
        Assert.Equal(ProjectionResult.IgnoredAsStale, dupAfterOffline.Result);
        Assert.False(await InGeoAsync(id));
    }
}
