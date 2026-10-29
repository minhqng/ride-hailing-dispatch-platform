namespace Matching.Application;

/// <summary>
/// Process-local signal for the two outbound authority paths. A configuration
/// or credential failure becomes visible in /health/ready after the first
/// denied/unreachable call instead of leaving a green host that cannot match.
/// Initial state is healthy: no traffic means no authority evidence.
/// </summary>
public sealed class MatchingAuthorityHealth
{
    private int trip = 1;
    private int driver = 1;
    private string? reason;

    public bool Healthy => Volatile.Read(ref trip) == 1 && Volatile.Read(ref driver) == 1;
    public string? Reason => Volatile.Read(ref reason);

    public void MarkTripReachable() => Interlocked.Exchange(ref trip, 1);
    public void MarkTripUnreachable(string why)
    { Volatile.Write(ref reason, why); Interlocked.Exchange(ref trip, 0); }
    public void MarkDriverReachable() => Interlocked.Exchange(ref driver, 1);
    public void MarkDriverUnreachable(string why)
    { Volatile.Write(ref reason, why); Interlocked.Exchange(ref driver, 0); }
}
