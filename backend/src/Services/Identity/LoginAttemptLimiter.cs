using System.Collections.Concurrent;

namespace Identity;

/// <summary>
/// Per account+IP login failure window. Five failures within fifteen minutes
/// lock further attempts for the rest of that window. The limiter is
/// in-process: a multi-replica deployment must move this state to a shared
/// store, otherwise each replica enforces its own budget.
/// </summary>
public sealed class LoginAttemptLimiter
{
    public const int MaxFailures = 5;
    public static readonly TimeSpan Window = TimeSpan.FromMinutes(15);

    private sealed class Attempts
    {
        public readonly object Gate = new();
        public readonly Queue<DateTime> Failures = new();
    }

    private readonly ConcurrentDictionary<string, Attempts> _attempts =
        new(StringComparer.Ordinal);

    public bool IsLocked(string accountIdentifier, string clientKey, DateTime now)
    {
        if (!_attempts.TryGetValue(Key(accountIdentifier, clientKey), out var attempts))
            return false;

        lock (attempts.Gate)
        {
            Trim(attempts, now);
            return attempts.Failures.Count >= MaxFailures;
        }
    }

    public void RecordFailure(string accountIdentifier, string clientKey, DateTime now)
    {
        var attempts = _attempts.GetOrAdd(Key(accountIdentifier, clientKey),
            static _ => new Attempts());
        lock (attempts.Gate)
        {
            Trim(attempts, now);
            attempts.Failures.Enqueue(now);
        }
    }

    public void Reset(string accountIdentifier, string clientKey) =>
        _attempts.TryRemove(Key(accountIdentifier, clientKey), out _);

    private static void Trim(Attempts attempts, DateTime now)
    {
        var cutoff = now - Window;
        while (attempts.Failures.Count > 0 && attempts.Failures.Peek() <= cutoff)
            attempts.Failures.Dequeue();
    }

    private static string Key(string accountIdentifier, string clientKey) =>
        accountIdentifier + "\n" + clientKey;
}
