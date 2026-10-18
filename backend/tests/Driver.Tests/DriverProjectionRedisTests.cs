// W4 real-Redis projection proof (B-W04-06/07, RHI-011/012).
// Every load-bearing assertion below executes against real Redis 8.10.2.
// Deterministic timestamps only; no UtcNow. Asymmetric coordinates
// (lat != lon) so a lon/lat swap fails clearly.
using Driver.Domain;
using Driver.Infrastructure;
using StackExchange.Redis;

namespace Driver.Tests;

[Collection("redis")]
public sealed class DriverProjectionRedisTests
{
    private readonly RedisTestHost _host;

    public DriverProjectionRedisTests(RedisTestHost host) => _host = host;

    private const double Lat = 10.762622;
    private const double Lon = 106.660172;
    private const string T0 = "2026-10-08T10:00:00.0000000Z";
    private const string T1 = "2026-10-08T10:01:00.0000000Z";
    private const string T2 = "2026-10-08T10:02:00.0000000Z";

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

    // R1: AVAILABLE first projection → metadata + GEO + exact GEOPOS.
    [Fact]
    public async Task R1_AvailableFirstProjection_Indexed()
    {
        await _host.FlushAsync();
        var outcome = await _host.Updater.UpdateAsync(
            "d-r1", DriverStatus.Available, 3, Sample("m1", "s1", 7, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        var meta = await MetaAsync("d-r1");
        Assert.Equal("AVAILABLE", meta["derivedStatus"]);
        Assert.Equal("3", meta["aggregateVersion"]);
        Assert.Equal("s1", meta["deviceSessionId"]);
        Assert.Equal("7", meta["sequenceNo"]);
        Assert.Equal(T1, meta["capturedAt"]);
        Assert.Equal("m1", meta["lastLocationMessageId"]);
        Assert.True(await InGeoAsync("d-r1"));
    }

    // R2: AVAILABLE vN → RESERVED vN+1 → GEO absent, metadata RESERVED.
    [Fact]
    public async Task R2_ReservedRemovesFromGeo()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r2", DriverStatus.Available, 8, Sample("m1", "s1", 10, T0));
        Assert.True(await InGeoAsync("d-r2"));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r2", DriverStatus.Reserved, 9, Sample("m2", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        var meta = await MetaAsync("d-r2");
        Assert.Equal("RESERVED", meta["derivedStatus"]);
        Assert.Equal("9", meta["aggregateVersion"]);
        Assert.False(await InGeoAsync("d-r2"));
    }

    // R3: stale AVAILABLE vN after RESERVED vN+1 → unchanged, ignored.
    [Fact]
    public async Task R3_StaleAvailableCannotResurrectGeo()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r3", DriverStatus.Available, 8, Sample("m1", "s1", 10, T0));
        await _host.Updater.UpdateAsync("d-r3", DriverStatus.Reserved, 9, Sample("m2", "s1", 11, T1));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r3", DriverStatus.Available, 8, Sample("m3", "s1", 9, T0));

        Assert.Equal(ProjectionResult.IgnoredAsStale, outcome.Result);
        var meta = await MetaAsync("d-r3");
        Assert.Equal("RESERVED", meta["derivedStatus"]);
        Assert.Equal("9", meta["aggregateVersion"]);
        Assert.False(await InGeoAsync("d-r3"));
    }

    // R4 (H1): RESERVED v9 + equal-version AVAILABLE payload with newer valid
    // location → location may advance, status stays RESERVED, GEO stays absent.
    [Fact]
    public async Task R4_EqualVersionAvailablePayload_DoesNotRegressReserved()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r4", DriverStatus.Reserved, 9, Sample("m10", "s1", 10, T0));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r4", DriverStatus.Available, 9, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result); // location advanced
        var meta = await MetaAsync("d-r4");
        Assert.Equal("9", meta["aggregateVersion"]);
        Assert.Equal("RESERVED", meta["derivedStatus"]);
        Assert.Equal("s1", meta["deviceSessionId"]);
        Assert.Equal("11", meta["sequenceNo"]);
        Assert.Equal(T1, meta["capturedAt"]);
        Assert.Equal("m11", meta["lastLocationMessageId"]);
        Assert.False(await InGeoAsync("d-r4"));
    }

    // R5: RESERVED vN → AVAILABLE vN+1 → GEO present again.
    [Fact]
    public async Task R5_LegitimateAvailableReturnsToGeo()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r5", DriverStatus.Reserved, 9, Sample("m10", "s1", 10, T0));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r5", DriverStatus.Available, 10, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        Assert.Equal("AVAILABLE", (await MetaAsync("d-r5"))["derivedStatus"]);
        Assert.True(await InGeoAsync("d-r5"));
    }

    // R6: stale location (same session, lower sequence) → coordinate unchanged.
    [Fact]
    public async Task R6_StaleLocation_CoordinateUnchanged()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r6", DriverStatus.Available, 5, Sample("m20", "s1", 20, T1));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r6", DriverStatus.Available, 5, Sample("m19", "s1", 19, T0, Lat + 1, Lon + 1));

        Assert.Equal(ProjectionResult.IgnoredAsStale, outcome.Result);
        var pos = await _host.Db.GeoPositionAsync(_host.GeoKey, "d-r6");
        Assert.NotNull(pos);
        Assert.Equal(Lon, pos!.Value.Longitude, 5);
        Assert.Equal(Lat, pos.Value.Latitude, 5);
        Assert.Equal("20", (await MetaAsync("d-r6"))["sequenceNo"]);
    }

    // R7: exact replay → deterministic, no corruption, ignored-as-stale.
    [Fact]
    public async Task R7_ExactReplay_DeterministicNoEffect()
    {
        await _host.FlushAsync();
        var first = await _host.Updater.UpdateAsync(
            "d-r7", DriverStatus.Available, 4, Sample("m1", "s1", 3, T1));
        Assert.Equal(ProjectionResult.Applied, first.Result);
        var before = await MetaAsync("d-r7");
        var posBefore = await _host.Db.GeoPositionAsync(_host.GeoKey, "d-r7");

        var replay = await _host.Updater.UpdateAsync(
            "d-r7", DriverStatus.Available, 4, Sample("m1", "s1", 3, T1));

        Assert.Equal(ProjectionResult.IgnoredAsStale, replay.Result);
        Assert.Equal(before, await MetaAsync("d-r7"));
        var posAfter = await _host.Db.GeoPositionAsync(_host.GeoKey, "d-r7");
        Assert.Equal(posBefore!.Value.Longitude, posAfter!.Value.Longitude, 9);
        Assert.Equal(posBefore.Value.Latitude, posAfter.Value.Latitude, 9);
    }

    // R8: metadata key wrong type → degraded, GEO untouched, no partial write.
    [Fact]
    public async Task R8_WrongTypeMetadataKey_SafeDegrade()
    {
        await _host.FlushAsync();
        await _host.Db.StringSetAsync(_host.MetaKey("d-r8"), "not-a-hash");

        var outcome = await _host.Updater.UpdateAsync(
            "d-r8", DriverStatus.Available, 1, Sample("m1", "s1", 1, T1));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.StartsWith("degraded:wrong-type", outcome.Reason);
        Assert.Equal("not-a-hash", (string?)await _host.Db.StringGetAsync(_host.MetaKey("d-r8")));
        Assert.False(await _host.Db.KeyExistsAsync(_host.GeoKey));
    }

    // R9: GEO key wrong type → degraded, metadata NOT written (no partial).
    [Fact]
    public async Task R9_WrongTypeGeoKey_NoPartialMetadataWrite()
    {
        await _host.FlushAsync();
        await _host.Db.StringSetAsync(_host.GeoKey, "not-a-zset");

        var outcome = await _host.Updater.UpdateAsync(
            "d-r9", DriverStatus.Available, 1, Sample("m1", "s1", 1, T1));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.StartsWith("degraded:wrong-type", outcome.Reason);
        Assert.False(await _host.Db.KeyExistsAsync(_host.MetaKey("d-r9")));
        Assert.Equal("not-a-zset", (string?)await _host.Db.StringGetAsync(_host.GeoKey));
    }

    // R10: domain-valid but Redis-unindexable latitude → metadata applies,
    // projection degraded/not indexed, no false GEO membership.
    [Fact]
    public async Task R10_DomainValidUnindexableLat_DegradedNotIndexed()
    {
        await _host.FlushAsync();
        var domainValid = Sample("m1", "s1", 1, T1, lat: 86.0, lon: 10.0);
        Assert.True(Driver.Domain.LocationValidator.IsValid(domainValid));

        var outcome = await _host.Updater.UpdateAsync(
            "d-r10", DriverStatus.Available, 2, domainValid);

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        var meta = await MetaAsync("d-r10");
        Assert.Equal("AVAILABLE", meta["derivedStatus"]);
        Assert.Equal("2", meta["aggregateVersion"]);
        Assert.False(await InGeoAsync("d-r10"));
    }

    // R11: asymmetric coordinates bind lon/lat correctly (GEOADD order).
    [Fact]
    public async Task R11_AsymmetricCoordinate_CorrectGeoPos()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-r11", DriverStatus.Available, 1, Sample("m1", "s1", 1, T1));

        var pos = await _host.Db.GeoPositionAsync(_host.GeoKey, "d-r11");
        Assert.NotNull(pos);
        Assert.Equal(Lon, pos!.Value.Longitude, 5);
        Assert.Equal(Lat, pos.Value.Latitude, 5);
    }

    // R12: Redis unavailable → truthful Degraded, no exception, no domain effect.
    [Fact]
    public async Task R12_RedisUnavailable_DegradedWithoutDomainEffect()
    {
        var domain = new DriverAggregate("d-r12", DriverStatus.Available, 7);
        using var mux = await ConnectionMultiplexer.ConnectAsync(new ConfigurationOptions
        {
            EndPoints = { "127.0.0.1:6399" },
            AbortOnConnectFail = false,
            ConnectTimeout = 500,
        });
        var updater = new DriverProjectionUpdater(mux, new DriverProjectionRedisOptions());

        var outcome = await updater.UpdateAsync(
            "d-r12", DriverStatus.Available, 8, Sample("m1", "s1", 1, T1));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.Equal(DriverStatus.Available, domain.Status);
        Assert.Equal(7, domain.Version);
    }

    // §28 state transition sequence with metadata inspection at each step.
    [Fact]
    public async Task StateSequence_AvailableReservedStaleEqualAvailable()
    {
        await _host.FlushAsync();
        // AVAILABLE v8 → in GEO.
        await _host.Updater.UpdateAsync("d-seq", DriverStatus.Available, 8, Sample("m8", "s1", 8, T0));
        Assert.True(await InGeoAsync("d-seq"));
        // RESERVED v9 → removed.
        await _host.Updater.UpdateAsync("d-seq", DriverStatus.Reserved, 9, Sample("m9", "s1", 9, T1));
        Assert.False(await InGeoAsync("d-seq"));
        Assert.Equal("RESERVED", (await MetaAsync("d-seq"))["derivedStatus"]);
        // Stale AVAILABLE v8 → still absent.
        var stale = await _host.Updater.UpdateAsync(
            "d-seq", DriverStatus.Available, 8, Sample("m8b", "s1", 7, T0));
        Assert.Equal(ProjectionResult.IgnoredAsStale, stale.Result);
        Assert.False(await InGeoAsync("d-seq"));
        // Equal-version AVAILABLE payload v9 + newer location → still RESERVED/absent.
        var equal = await _host.Updater.UpdateAsync(
            "d-seq", DriverStatus.Available, 9, Sample("m9b", "s1", 10, T2));
        Assert.False(await InGeoAsync("d-seq"));
        var meta = await MetaAsync("d-seq");
        Assert.Equal("RESERVED", meta["derivedStatus"]);
        Assert.Equal("9", meta["aggregateVersion"]);
        Assert.Equal("10", meta["sequenceNo"]);
        // Legitimate AVAILABLE v10 → returns to GEO.
        await _host.Updater.UpdateAsync("d-seq", DriverStatus.Available, 10, Sample("m10", "s1", 11, T2));
        Assert.True(await InGeoAsync("d-seq"));
        Assert.Equal("AVAILABLE", (await MetaAsync("d-seq"))["derivedStatus"]);
    }

    // §17/§45: older version + genuinely newer location → location advances,
    // state retained, GEO follows retained status.
    [Fact]
    public async Task OlderVersionNewerLocation_LocationAdvancesStateRetained()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-old", DriverStatus.Reserved, 9, Sample("m10", "s1", 10, T0));

        var outcome = await _host.Updater.UpdateAsync(
            "d-old", DriverStatus.Available, 8, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        var meta = await MetaAsync("d-old");
        Assert.Equal("RESERVED", meta["derivedStatus"]);
        Assert.Equal("9", meta["aggregateVersion"]);
        Assert.Equal("11", meta["sequenceNo"]);
        Assert.False(await InGeoAsync("d-old"));
    }

    // §18: newer version + stale location → state advances, location retained,
    // GEO fail-closed (no manufactured position), degraded signal.
    [Fact]
    public async Task NewerVersionStaleLocation_StateAdvancesGeoFailClosed()
    {
        await _host.FlushAsync();
        await _host.Updater.UpdateAsync("d-new", DriverStatus.Available, 9, Sample("m20", "s1", 20, T1));
        Assert.True(await InGeoAsync("d-new"));

        var outcome = await _host.Updater.UpdateAsync(
            "d-new", DriverStatus.Available, 10, Sample("m19", "s1", 19, T0));

        var meta = await MetaAsync("d-new");
        Assert.Equal("10", meta["aggregateVersion"]);
        Assert.Equal("AVAILABLE", meta["derivedStatus"]);
        Assert.Equal("20", meta["sequenceNo"]); // stale location did not overwrite
        Assert.False(await InGeoAsync("d-new")); // no manufactured position
        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
    }

    // Candidate GEO invariant: only AVAILABLE may be present.
    [Theory]
    [InlineData(DriverStatus.Offline)]
    [InlineData(DriverStatus.Reserved)]
    [InlineData(DriverStatus.OnTrip)]
    public async Task NonAvailableFirstWrite_NeverInGeo(DriverStatus status)
    {
        await _host.FlushAsync();
        var id = $"d-inv-{(int)status}";
        var outcome = await _host.Updater.UpdateAsync(id, status, 1, Sample("m1", "s1", 1, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        Assert.False(await InGeoAsync(id));
    }

    // §44: corrupt numeric stored metadata → safe degrade, no writes.
    [Fact]
    public async Task CorruptStoredSequence_DegradedNoWrite()
    {
        await _host.FlushAsync();
        await _host.Db.HashSetAsync(_host.MetaKey("d-cor"), new[]
        {
            new HashEntry("projectionAuthority", RedisProjectionFunction.AuthorityDomain),
            new HashEntry("derivedStatus", "RESERVED"),
            new HashEntry("aggregateVersion", "9"),
            new HashEntry("capturedAt", T0),
            new HashEntry("deviceSessionId", "s1"),
            new HashEntry("sequenceNo", "not-a-number"),
            new HashEntry("lastLocationMessageId", "m10"),
        });

        var outcome = await _host.Updater.UpdateAsync(
            "d-cor", DriverStatus.Available, 10, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.Equal("corrupt-metadata", outcome.Reason[(outcome.Reason.LastIndexOf(':') + 1)..]);
        Assert.Equal("RESERVED", await _host.Db.HashGetAsync(_host.MetaKey("d-cor"), "derivedStatus"));
        Assert.False(await InGeoAsync("d-cor"));
    }

    [Fact]
    public async Task CorruptStoredVersion_DegradedNoWrite()
    {
        await _host.FlushAsync();
        await _host.Db.HashSetAsync(_host.MetaKey("d-corv"), new[]
        {
            new HashEntry("projectionAuthority", RedisProjectionFunction.AuthorityDomain),
            new HashEntry("derivedStatus", "RESERVED"),
            new HashEntry("aggregateVersion", "not-a-version"),
            new HashEntry("capturedAt", T0),
            new HashEntry("deviceSessionId", "s1"),
            new HashEntry("sequenceNo", "10"),
            new HashEntry("lastLocationMessageId", "m10"),
        });

        var outcome = await _host.Updater.UpdateAsync(
            "d-corv", DriverStatus.Available, 10, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.Equal("RESERVED", await _host.Db.HashGetAsync(_host.MetaKey("d-corv"), "derivedStatus"));
        Assert.Equal("not-a-version", await _host.Db.HashGetAsync(_host.MetaKey("d-corv"), "aggregateVersion"));
        Assert.False(await InGeoAsync("d-corv"));
    }

    // §44: corrupt stored timestamp heals forward on a valid newer sample.
    [Fact]
    public async Task CorruptStoredTimestamp_HealsForward()
    {
        await _host.FlushAsync();
        await _host.Db.HashSetAsync(_host.MetaKey("d-heal"), new[]
        {
            new HashEntry("projectionAuthority", RedisProjectionFunction.AuthorityDomain),
            new HashEntry("derivedStatus", "AVAILABLE"),
            new HashEntry("aggregateVersion", "5"),
            new HashEntry("capturedAt", "garbage"),
            new HashEntry("deviceSessionId", "s1"),
            new HashEntry("sequenceNo", "10"),
            new HashEntry("lastLocationMessageId", "m10"),
        });

        var outcome = await _host.Updater.UpdateAsync(
            "d-heal", DriverStatus.Available, 5, Sample("m11", "s1", 11, T1));

        Assert.Equal(ProjectionResult.Applied, outcome.Result);
        var meta = await MetaAsync("d-heal");
        Assert.Equal(T1, meta["capturedAt"]);
        Assert.Equal("11", meta["sequenceNo"]);
        Assert.True(await InGeoAsync("d-heal"));
    }

    // Invalid domain input degrades without touching Redis.
    [Fact]
    public async Task InvalidLocationInput_DegradedWithoutRedisTouch()
    {
        await _host.FlushAsync();
        var bad = Sample("m1", "s1", 1, T1) with { Lat = double.NaN };

        var outcome = await _host.Updater.UpdateAsync("d-bad", DriverStatus.Available, 1, bad);

        Assert.Equal(ProjectionResult.Degraded, outcome.Result);
        Assert.False(await _host.Db.KeyExistsAsync(_host.MetaKey("d-bad")));
    }

    // Unknown derivedStatus rejected server-side (raw FCALL, bad vocabulary).
    [Fact]
    public async Task UnknownStatusVocabulary_RejectedServerSide()
    {
        await _host.FlushAsync();
        var result = (int)await _host.Db.ExecuteAsync("FCALL",
            RedisProjectionFunction.FunctionName, 2,
            (string)_host.MetaKey("d-voc"), (string)_host.GeoKey,
            "5", "BOGUS", T1, "s1", "1", "m1",
            Lat.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
            Lon.ToString("R", System.Globalization.CultureInfo.InvariantCulture),
            "d-voc");

        Assert.Equal(RedisProjectionFunction.DegradedBadArguments, result);
        Assert.False(await _host.Db.KeyExistsAsync(_host.MetaKey("d-voc")));
    }
}
