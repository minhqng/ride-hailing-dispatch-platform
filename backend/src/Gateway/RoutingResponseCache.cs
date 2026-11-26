namespace Gateway;

/// <summary>
/// Bounded, TTL-limited, least-recently-used in-memory cache for successful
/// Valhalla responses. Entry count and retained bytes are both capped so a
/// burst of large matrix payloads cannot exhaust gateway memory. Expiry is
/// lazy: an entry is removed when it is read after its TTL, and older entries
/// are evicted when either bound is reached.
/// </summary>
public sealed class RoutingResponseCache
{
    public sealed record Entry(int StatusCode, string? ContentType, byte[] Body);

    private sealed class Node(string key, Entry payload, long expiresAtUtcTicks, long size)
    {
        public string Key { get; } = key;
        public Entry Payload { get; } = payload;
        public long ExpiresAtUtcTicks { get; } = expiresAtUtcTicks;
        public long Size { get; } = size;
    }

    private readonly int _maxEntries;
    private readonly long _maxBytes;
    private readonly TimeSpan _ttl;
    private readonly TimeProvider _timeProvider;
    private readonly object _gate = new();
    private readonly Dictionary<string, LinkedListNode<Node>> _nodes = new(StringComparer.Ordinal);
    private readonly LinkedList<Node> _lru = new();
    private long _retainedBytes;

    public RoutingResponseCache(int maxEntries, long maxBytes, TimeSpan ttl, TimeProvider? timeProvider = null)
    {
        if (maxEntries < 1) throw new ArgumentOutOfRangeException(nameof(maxEntries));
        if (maxBytes < 1) throw new ArgumentOutOfRangeException(nameof(maxBytes));
        if (ttl <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(ttl));
        _maxEntries = maxEntries;
        _maxBytes = maxBytes;
        _ttl = ttl;
        _timeProvider = timeProvider ?? TimeProvider.System;
    }

    public int Count
    {
        get { lock (_gate) return _nodes.Count; }
    }

    public long RetainedBytes
    {
        get { lock (_gate) return _retainedBytes; }
    }

    public bool TryGet(string key, out Entry entry)
    {
        lock (_gate)
        {
            if (!_nodes.TryGetValue(key, out var node))
            {
                entry = null!;
                return false;
            }
            if (node.Value.ExpiresAtUtcTicks <= _timeProvider.GetUtcNow().UtcTicks)
            {
                Remove(node);
                entry = null!;
                return false;
            }
            // Refresh recency only on a hit; expired entries never become hot.
            _lru.Remove(node);
            _lru.AddFirst(node);
            entry = node.Value.Payload;
            return true;
        }
    }

    public void Set(string key, Entry entry)
    {
        var size = (long)entry.Body.Length + (key.Length * sizeof(char)) + 64;
        lock (_gate)
        {
            if (_nodes.Remove(key, out var existing))
            {
                _lru.Remove(existing);
                _retainedBytes -= existing.Value.Size;
            }
            // A single response larger than the whole byte bound is served but
            // never retained.
            if (size > _maxBytes) return;
            while (_nodes.Count >= _maxEntries || _retainedBytes + size > _maxBytes)
            {
                var oldest = _lru.Last;
                if (oldest is null) break;
                Remove(oldest);
            }
            var node = new Node(key, entry, _timeProvider.GetUtcNow().Add(_ttl).UtcTicks, size);
            _nodes[key] = _lru.AddFirst(node);
            _retainedBytes += size;
        }
    }

    public void Clear()
    {
        lock (_gate)
        {
            _nodes.Clear();
            _lru.Clear();
            _retainedBytes = 0;
        }
    }

    private void Remove(LinkedListNode<Node> node)
    {
        _lru.Remove(node);
        _nodes.Remove(node.Value.Key);
        _retainedBytes -= node.Value.Size;
    }
}
