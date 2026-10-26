using Driver.Domain;
using Driver.Infrastructure;

namespace Driver.Tests;

[Collection("redis")]
public sealed class DriverTripProjectionRedisTests(RedisTestHost redis)
{
    private static readonly DateTime CapturedAt = new(2026, 10, 23, 10, 0, 0, DateTimeKind.Utc);
    private static LocationSample Sample(string message, long sequence) =>
        new(message, "trip-session", sequence, CapturedAt.AddSeconds(sequence), 10.76, 106.66, 5);

    [Fact]
    public async Task New_library_coexists_with_loaded_v3_and_updater_selects_corrected_function()
    {
        await redis.FlushAsync();
        // Reconstruct the previous executable library's names and guard. Both
        // libraries run in real Redis; this does not substitute a fake updater.
        var previous = RedisProjectionFunction.LibrarySource.Replace("_v4", "_v3", StringComparison.Ordinal)
            .Replace("if final_status == 'AVAILABLE' and (status ~= 'AVAILABLE' or ver ~= tonumber(final_ver)) then",
                "if status == 'AVAILABLE' and final_status == 'AVAILABLE' and ver ~= tonumber(final_ver) then",
                StringComparison.Ordinal);
        await redis.Db.ExecuteAsync("FUNCTION", "LOAD", previous);
        async Task<string?> ReadPreviousSource()
        {
            var libraries = (StackExchange.Redis.RedisResult[])(await redis.Db.ExecuteAsync(
                "FUNCTION", "LIST", "LIBRARYNAME", "driver_projection_v3", "WITHCODE"))!;
            var fields = (StackExchange.Redis.RedisResult[])Assert.Single(libraries)!;
            for (var index = 0; index < fields.Length; index += 2)
                if ((string?)fields[index] == "library_code") return (string?)fields[index + 1];
            return null;
        }
        try
        {
            await redis.Db.ExecuteAsync("FUNCTION", "DELETE", RedisProjectionFunction.LibraryName);
            Assert.Equal(previous, await ReadPreviousSource());
            var updater = new DriverProjectionUpdater(redis.Mux, new DriverProjectionRedisOptions());
            Assert.True(await updater.EnsureFunctionAsync());
            Assert.Equal(previous, await ReadPreviousSource());
            const string id = "trip-library-upgrade";
            await updater.UpdateStatusAsync(id, DriverStatus.Available, 10);
            Assert.Equal(ProjectionResult.IgnoredAsStale,
                (await updater.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("late", 1))).Result);
            Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            // v3 remains registered and callable under its own identity.
            Assert.Equal(0, (int)await redis.Db.ExecuteAsync("FCALL", "update_driver_status_v3", 2,
                redis.MetaKey(id), redis.GeoKey, "9", "ON_TRIP", id));
        }
        finally
        {
            await redis.Db.ExecuteAsync("FUNCTION", "DELETE", "driver_projection_v3");
            await redis.Updater.EnsureFunctionAsync();
        }
    }

    [Fact]
    public async Task OnTrip_tracks_newer_locations_without_geo_or_business_version_changes()
    {
        await redis.FlushAsync();
        const string id = "trip-tracking";
        await redis.Updater.UpdateAsync(id, DriverStatus.Available, 7, Sample("available", 0));
        Assert.NotNull(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        Assert.Equal(ProjectionResult.Applied,
            (await redis.Updater.UpdateStatusAsync(id, DriverStatus.OnTrip, 9)).Result);
        foreach (var sequence in new long[] { 1, 2 })
        {
            var outcome = await redis.Updater.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("trip-" + sequence, sequence));
            Assert.Equal(ProjectionResult.Applied, outcome.Result);
            Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            Assert.Equal("ON_TRIP", await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus"));
            Assert.Equal("9", await redis.Db.HashGetAsync(redis.MetaKey(id), "aggregateVersion"));
            Assert.Equal(sequence.ToString(), await redis.Db.HashGetAsync(redis.MetaKey(id), "sequenceNo"));
        }
    }

    [Fact]
    public async Task Delayed_on_trip_location_cannot_restore_completion_eligibility_or_replace_fresh_available_location()
    {
        await redis.FlushAsync();
        const string id = "trip-completion-delayed-location";
        await redis.Updater.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("trip", 1));
        await redis.Updater.UpdateStatusAsync(id, DriverStatus.Available, 10);
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        // Delivery order models an accepted v9 sample arriving after v10 completion.
        var delayed = await redis.Updater.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("late-trip", 2));
        Assert.Equal(ProjectionResult.IgnoredAsStale, delayed.Result);
        Assert.Equal("1", await redis.Db.HashGetAsync(redis.MetaKey(id), "sequenceNo"));
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        var fresh = await redis.Updater.UpdateAsync(id, DriverStatus.Available, 10, Sample("fresh", 3));
        Assert.Equal(ProjectionResult.Applied, fresh.Result);
        var score = await redis.Db.SortedSetScoreAsync(redis.GeoKey, id);
        Assert.NotNull(score);
        Assert.Equal(ProjectionResult.IgnoredAsStale,
            (await redis.Updater.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("later-delivery", 4))).Result);
        Assert.Equal(score, await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
        Assert.Equal("fresh", await redis.Db.HashGetAsync(redis.MetaKey(id), "lastLocationMessageId"));
        Assert.Equal("AVAILABLE", await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus"));
        Assert.Equal("10", await redis.Db.HashGetAsync(redis.MetaKey(id), "aggregateVersion"));
    }

    [Fact]
    public async Task Recreated_updater_restores_missing_library_and_completion_waits_for_current_location()
    {
        await redis.FlushAsync();
        const string id = "trip-projection-recovery";
        await redis.Updater.UpdateStatusAsync(id, DriverStatus.OnTrip, 9);
        Assert.False(await redis.Db.HashExistsAsync(redis.MetaKey(id), "capturedAt"));
        await redis.Db.ExecuteAsync("FUNCTION", "DELETE", RedisProjectionFunction.LibraryName);
        var restarted = new DriverProjectionUpdater(redis.Mux, new DriverProjectionRedisOptions());

        Assert.Equal(ProjectionResult.Applied,
            (await restarted.UpdateStatusAsync(id, DriverStatus.Available, 10)).Result);
        Assert.False(await redis.Db.HashExistsAsync(redis.MetaKey(id), "capturedAt"));
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
        Assert.Equal(ProjectionResult.IgnoredAsStale,
            (await restarted.UpdateAsync(id, DriverStatus.OnTrip, 9, Sample("late", 1))).Result);
        Assert.False(await redis.Db.HashExistsAsync(redis.MetaKey(id), "capturedAt"));
        Assert.Equal(ProjectionResult.Applied,
            (await restarted.UpdateAsync(id, DriverStatus.Available, 10, Sample("current", 2))).Result);
        Assert.NotNull(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
    }
}
