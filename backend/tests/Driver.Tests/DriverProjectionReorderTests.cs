using Driver.Domain;
using Driver.Infrastructure;
using StackExchange.Redis;
using Xunit.Abstractions;

namespace Driver.Tests;

[Collection("redis")]
public sealed class DriverProjectionReorderTests(RedisTestHost redis, ITestOutputHelper output)
{
    private static readonly DateTime CapturedAt = new(2026, 10, 24, 10, 0, 0, DateTimeKind.Utc);
    private sealed record Update(string Name, DriverStatus Status, int Version, long? Sequence = null, long Epoch = 2);
    private static LocationSample Sample(string message, long sequence, long epoch) =>
        new(message, "session-" + epoch, sequence, CapturedAt.AddSeconds(sequence), 10.76, 106.66, 5);

    [Theory]
    [InlineData(-1)] // reverse input order
    [InlineData(271828)]
    [InlineData(314159)]
    [InlineData(20261024)]
    public async Task Fixed_orderings_preserve_authority_and_recover_geo_only_with_current_location(int seed)
    {
        await redis.FlushAsync();
        var previous = RedisProjectionFunction.LibrarySource.Replace("_v4", "_v3", StringComparison.Ordinal)
            .Replace("if final_status == 'AVAILABLE' and (status ~= 'AVAILABLE' or ver ~= tonumber(final_ver)) then",
                "if status == 'AVAILABLE' and final_status == 'AVAILABLE' and ver ~= tonumber(final_ver) then", StringComparison.Ordinal);
        await redis.Db.ExecuteAsync("FUNCTION", "LOAD", previous);
        try
        {
            var id = "reorder-" + seed;
            await redis.Updater.FenceSessionAsync(id, 2);
            Update[] updates =
            [
                new("available", DriverStatus.Available, 1, 1),
                new("reserved", DriverStatus.Reserved, 2),
                new("on-trip", DriverStatus.OnTrip, 3, 3),
                new("completion", DriverStatus.Available, 4),
                new("offline", DriverStatus.Offline, 5),
                new("old-available-after-reserve", DriverStatus.Available, 1, 8),
                new("delayed-on-trip-after-completion", DriverStatus.OnTrip, 3, 9),
                new("duplicate-location", DriverStatus.Available, 1, 1),
                new("duplicate-location", DriverStatus.Available, 1, 1),
                new("out-of-order-sequence", DriverStatus.Reserved, 2, 2),
                new("old-session-after-recovery", DriverStatus.Available, 99, 99, 1),
            ];
            if (seed == -1) Array.Reverse(updates);
            else
            {
                var random = new Random(seed);
                for (var index = updates.Length - 1; index > 0; index--)
                {
                    var swap = random.Next(index + 1);
                    (updates[index], updates[swap]) = (updates[swap], updates[index]);
                }
            }
            output.WriteLine("seed={0}; order={1}", seed, string.Join(",", updates.Select(x => x.Name)));
            var maximumVersion = 0;
            long maximumSequence = -1;
            var statuses = new Dictionary<int, string>
            {
                [1] = "AVAILABLE", [2] = "RESERVED", [3] = "ON_TRIP", [4] = "AVAILABLE", [5] = "OFFLINE",
            };
            foreach (var update in updates)
            {
                var before = await redis.Db.HashGetAllAsync(redis.MetaKey(id));
                if (update.Sequence is long sequence)
                    await redis.Updater.UpdateAsync(id, update.Status, update.Version,
                        Sample(update.Name, sequence, update.Epoch), sessionEpoch: update.Epoch);
                else await redis.Updater.UpdateStatusAsync(id, update.Status, update.Version);
                if (update.Epoch < 2)
                {
                    Assert.Equal(before.OrderBy(x => x.Name.ToString()),
                        (await redis.Db.HashGetAllAsync(redis.MetaKey(id))).OrderBy(x => x.Name.ToString()));
                    continue;
                }
                maximumVersion = Math.Max(maximumVersion, update.Version);
                var status = await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus");
                Assert.Equal(statuses[maximumVersion], (string?)status);
                Assert.Equal(maximumVersion.ToString(), await redis.Db.HashGetAsync(redis.MetaKey(id), "aggregateVersion"));
                Assert.Equal("2", await redis.Db.HashGetAsync(redis.MetaKey(id), "sessionEpoch"));
                var seq = await redis.Db.HashGetAsync(redis.MetaKey(id), "sequenceNo");
                if (!seq.IsNull)
                {
                    Assert.True((long)seq >= maximumSequence, "Location sequence regressed in seed " + seed);
                    maximumSequence = (long)seq;
                }
                if (status != "AVAILABLE") Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
                // Equal-version conflicting status never overrides accepted authority.
                await redis.Updater.UpdateStatusAsync(id, status == "AVAILABLE" ? DriverStatus.OnTrip : DriverStatus.Available, maximumVersion);
                Assert.Equal(status, await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus"));
            }
            Assert.Equal("5", await redis.Db.HashGetAsync(redis.MetaKey(id), "aggregateVersion"));
            Assert.Equal("OFFLINE", await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus"));
            Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            // Both libraries remain callable; a delayed v3 status cannot undo v4 authority.
            Assert.Equal(0, (int)await redis.Db.ExecuteAsync("FCALL", "update_driver_status_v3", 2,
                redis.MetaKey(id), redis.GeoKey, "3", "ON_TRIP", id));
            Assert.Equal("5", await redis.Db.HashGetAsync(redis.MetaKey(id), "aggregateVersion"));

            await redis.Updater.FenceSessionAsync(id, 3);
            await redis.Updater.UpdateStatusAsync(id, DriverStatus.Available, 6);
            Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            await redis.Updater.UpdateAsync(id, DriverStatus.Available, 6, Sample("old-epoch", 999, 2), sessionEpoch: 2);
            Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            Assert.False(await redis.Db.HashExistsAsync(redis.MetaKey(id), "sequenceNo"));
            await redis.Updater.UpdateAsync(id, DriverStatus.Available, 6, Sample("fresh-current", 1, 3), sessionEpoch: 3);
            Assert.NotNull(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
            Assert.Equal("fresh-current", await redis.Db.HashGetAsync(redis.MetaKey(id), "lastLocationMessageId"));
            var position = await redis.Db.GeoPositionAsync(redis.GeoKey, id);
            Assert.NotNull(position);
            Assert.InRange(position.Value.Latitude, 10.75999, 10.76001);
            Assert.InRange(position.Value.Longitude, 106.65999, 106.66001);
            var metadata = await redis.Db.HashGetAllAsync(redis.MetaKey(id));
            foreach (var update in updates.Where(x => x.Sequence is not null))
                await redis.Updater.UpdateAsync(id, update.Status, update.Version,
                    Sample(update.Name, update.Sequence!.Value, update.Epoch), sessionEpoch: update.Epoch);
            Assert.Equal(metadata.OrderBy(x => x.Name.ToString()),
                (await redis.Db.HashGetAllAsync(redis.MetaKey(id))).OrderBy(x => x.Name.ToString()));
            Assert.Equal(position, await redis.Db.GeoPositionAsync(redis.GeoKey, id));
        }
        finally
        {
            await redis.Db.ExecuteAsync("FUNCTION", "DELETE", "driver_projection_v3");
        }
    }
}
