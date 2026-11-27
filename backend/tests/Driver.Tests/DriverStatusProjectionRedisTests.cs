using Driver.Domain;
using Driver.Infrastructure;

namespace Driver.Tests;

/// <summary>
/// Real Redis proof for status-only post-commit projection. No test creates
/// substitute coordinates: eligibility returns only through a later location
/// command at the exact authoritative version.
/// </summary>
[Collection("redis")]
public sealed class DriverStatusProjectionRedisTests
{
    private readonly RedisTestHost _host;

    public DriverStatusProjectionRedisTests(RedisTestHost host) => _host = host;

    private static LocationSample Sample(string message, long sequence, DateTime capturedAt) => new(
        message, "session-1", sequence, capturedAt, 10.762622, 106.660172, 5);

    private Task<bool> InGeoAsync(string id) => _host.Db.SortedSetScoreAsync(_host.GeoKey, id)
        .ContinueWith(task => task.Result.HasValue);

    [Theory]
    [InlineData(DriverStatus.Offline)]
    [InlineData(DriverStatus.Reserved)]
    [InlineData(DriverStatus.OnTrip)]
    public async Task StatusOnly_NonAvailable_RemovesGeoWithoutCoordinates(DriverStatus status)
    {
        await _host.FlushAsync();
        var id = $"status-only-{status}";
        var t0 = new DateTime(2026, 10, 18, 12, 0, 0, DateTimeKind.Utc);
        await _host.Updater.UpdateAsync(id, DriverStatus.Available, 4, Sample("online", 1, t0));
        Assert.True(await InGeoAsync(id));

        var result = await _host.Updater.UpdateStatusAsync(id, status, 5);

        Assert.Equal(ProjectionResult.Applied, result.Result);
        Assert.False(await InGeoAsync(id));
        var expectedStatus = status switch
        {
            DriverStatus.OnTrip => "ON_TRIP",
            _ => status.ToString().ToUpperInvariant(),
        };
        Assert.Equal(expectedStatus, await _host.Db.HashGetAsync(_host.MetaKey(id), "derivedStatus"));
        Assert.Equal("5", await _host.Db.HashGetAsync(_host.MetaKey(id), "aggregateVersion"));
    }

    [Fact]
    public async Task StatusOnly_Available_DoesNotGrantGeoUntilFreshCurrentVersionLocation()
    {
        await _host.FlushAsync();
        const string id = "status-only-release";
        var t0 = new DateTime(2026, 10, 18, 12, 0, 0, DateTimeKind.Utc);
        await _host.Updater.UpdateAsync(id, DriverStatus.Reserved, 7, Sample("reserve", 4, t0));

        var available = await _host.Updater.UpdateStatusAsync(id, DriverStatus.Available, 8);

        Assert.Equal(ProjectionResult.Applied, available.Result);
        Assert.False(await InGeoAsync(id));

        // A pre-release location retains v7 and cannot revive v8 eligibility.
        var old = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 7, Sample("old", 5, t0.AddSeconds(1)));
        Assert.Equal(ProjectionResult.IgnoredAsStale, old.Result);
        Assert.False(await InGeoAsync(id));

        var fresh = await _host.Updater.UpdateAsync(id, DriverStatus.Available, 8, Sample("fresh", 6, t0.AddSeconds(2)));
        Assert.Equal(ProjectionResult.Applied, fresh.Result);
        Assert.True(await InGeoAsync(id));
    }

    [Fact]
    public async Task AvailableStatusWithLastLocation_RestoresGeoAtExactRevision()
    {
        await _host.FlushAsync();
        const string id = "status-location-restore";
        var t0 = new DateTime(2026, 10, 18, 12, 0, 0, DateTimeKind.Utc);
        await _host.Updater.UpdateAsync(id, DriverStatus.Reserved, 7, Sample("reserve", 4, t0));
        await _host.Updater.UpdateStatusAsync(id, DriverStatus.Available, 8);
        Assert.False(await InGeoAsync(id));

        var restored = await _host.Updater.UpdateStatusWithLocationAsync(
            id, DriverStatus.Available, 8, 10.762622, 106.660172);

        Assert.Equal(ProjectionResult.Applied, restored.Result);
        Assert.True(await InGeoAsync(id));
        // The original sample time is preserved; restore never fabricates freshness.
        Assert.Equal(t0.ToString("o"), await _host.Db.HashGetAsync(_host.MetaKey(id), "capturedAt"));

        await _host.Updater.UpdateStatusAsync(id, DriverStatus.Reserved, 9);
        var stale = await _host.Updater.UpdateStatusWithLocationAsync(
            id, DriverStatus.Available, 8, 10.762622, 106.660172);
        Assert.Equal(ProjectionResult.IgnoredAsStale, stale.Result);
        Assert.False(await InGeoAsync(id));
    }

    [Fact]
    public async Task LegacyProjectionDomain_IsRejectedWithoutWrite()
    {
        await _host.FlushAsync();
        const string id = "legacy-domain";
        await _host.Db.HashSetAsync(_host.MetaKey(id), new[]
        {
            new StackExchange.Redis.HashEntry("derivedStatus", "AVAILABLE"),
            new StackExchange.Redis.HashEntry("aggregateVersion", "999"),
        });

        var result = await _host.Updater.UpdateStatusAsync(id, DriverStatus.Offline, 1);

        Assert.Equal(ProjectionResult.Degraded, result.Result);
        Assert.Equal("degraded:legacy-projection-domain", result.Reason);
        Assert.Equal("AVAILABLE", await _host.Db.HashGetAsync(_host.MetaKey(id), "derivedStatus"));
        Assert.False(await InGeoAsync(id));
    }
}
