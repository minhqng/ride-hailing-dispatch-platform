using System.Text;
using Gateway;

namespace Gateway.Tests;

public sealed class RoutingResponseCacheTests
{
    private static RoutingResponseCache.Entry Entry(string body = "ok") =>
        new(200, "application/json", Encoding.UTF8.GetBytes(body));

    [Fact]
    public void MissThenHit()
    {
        var cache = new RoutingResponseCache(4, 1_000_000, TimeSpan.FromMinutes(5));

        Assert.False(cache.TryGet("route:a", out _));

        cache.Set("route:a", Entry("payload"));

        Assert.True(cache.TryGet("route:a", out var hit));
        Assert.Equal(200, hit.StatusCode);
        Assert.Equal("application/json", hit.ContentType);
        Assert.Equal("payload", Encoding.UTF8.GetString(hit.Body));
        Assert.Equal(1, cache.Count);
    }

    [Fact]
    public void EvictsLeastRecentlyUsedEntry()
    {
        var cache = new RoutingResponseCache(2, 1_000_000, TimeSpan.FromMinutes(5));
        cache.Set("route:a", Entry("a"));
        cache.Set("route:b", Entry("b"));
        Assert.True(cache.TryGet("route:a", out _)); // refresh a

        cache.Set("route:c", Entry("c"));

        Assert.True(cache.TryGet("route:a", out _));
        Assert.False(cache.TryGet("route:b", out _));
        Assert.True(cache.TryGet("route:c", out _));
        Assert.Equal(2, cache.Count);
    }

    [Fact]
    public void ExpiredEntryIsAMiss()
    {
        var clock = new ManualTimeProvider();
        var cache = new RoutingResponseCache(4, 1_000_000, TimeSpan.FromMinutes(5), clock);
        cache.Set("route:a", Entry());

        clock.Now += TimeSpan.FromMinutes(4);
        Assert.True(cache.TryGet("route:a", out _));

        clock.Now += TimeSpan.FromMinutes(2);
        Assert.False(cache.TryGet("route:a", out _));
        Assert.Equal(0, cache.Count);
    }

    [Fact]
    public void OversizedEntryIsServedButNotRetained()
    {
        var cache = new RoutingResponseCache(4, 100, TimeSpan.FromMinutes(5));
        cache.Set("route:a", Entry(new string('x', 500)));

        Assert.False(cache.TryGet("route:a", out _));
        Assert.Equal(0, cache.Count);
        Assert.Equal(0, cache.RetainedBytes);
    }

    [Fact]
    public void ByteBoundEvictsOlderEntries()
    {
        var cache = new RoutingResponseCache(16, 500, TimeSpan.FromMinutes(5));
        cache.Set("route:a", Entry(new string('a', 150)));
        cache.Set("route:b", Entry(new string('b', 150)));
        Assert.True(cache.TryGet("route:a", out _));
        Assert.True(cache.TryGet("route:b", out _));

        cache.Set("route:c", Entry(new string('c', 150)));

        Assert.False(cache.TryGet("route:a", out _));
        Assert.True(cache.TryGet("route:b", out _));
        Assert.True(cache.TryGet("route:c", out _));
        Assert.True(cache.RetainedBytes <= 500);
    }

    [Fact]
    public void ReplacementRefreshesExistingKey()
    {
        var cache = new RoutingResponseCache(1, 1_000_000, TimeSpan.FromMinutes(5));
        cache.Set("route:a", Entry("old"));
        cache.Set("route:a", Entry("new"));

        Assert.True(cache.TryGet("route:a", out var hit));
        Assert.Equal("new", Encoding.UTF8.GetString(hit.Body));
        Assert.Equal(1, cache.Count);
    }

    private sealed class ManualTimeProvider : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = DateTimeOffset.UnixEpoch;
        public override DateTimeOffset GetUtcNow() => Now;
    }
}
