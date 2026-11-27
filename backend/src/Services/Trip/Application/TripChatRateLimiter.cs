using System.Collections.Concurrent;
using Trip.Domain;

namespace Trip.Application;

// Best-effort pilot flood guard: a fixed-size sliding window per
// (trip, sender). It is process-local by design; multiple Trip instances do
// not share the budget. Every successful acquire records one send, and a
// rejected acquire records nothing. In-memory state growth is bounded by the
// number of distinct (trip, sender) pairs seen by this process.
public sealed class TripChatRateLimiter
{
    private static readonly TimeSpan Window = TimeSpan.FromMinutes(1);

    private readonly ConcurrentDictionary<string, Bucket> _buckets = new(StringComparer.Ordinal);

    public bool TryAcquire(Guid tripId, string senderId, DateTime nowUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(senderId);

        var key = $"{tripId:N}:{senderId}";
        var bucket = _buckets.GetOrAdd(key, static _ => new Bucket());
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        lock (bucket)
        {
            while (bucket.Timestamps.Count > 0 && now - bucket.Timestamps.Peek() >= Window)
            {
                bucket.Timestamps.Dequeue();
            }

            if (bucket.Timestamps.Count >= TripChatRules.MaxMessagesPerMinute)
            {
                return false;
            }

            bucket.Timestamps.Enqueue(now);
            return true;
        }
    }

    private sealed class Bucket
    {
        public Queue<DateTime> Timestamps { get; } = new();
    }
}
