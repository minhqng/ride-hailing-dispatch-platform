namespace Driver.Domain;

/// <summary>
/// Derived projection metadata (B-W04-05). Exact fields per 05B §8.
/// Redis shape only; never authority. Function + reorder guards tested in W04-06/07.
/// </summary>
public sealed record DriverProjection(
    string DriverId,
    string DerivedStatus,
    int AggregateVersion,
    DateTime CapturedAt,
    string DeviceSessionId,
    long SequenceNo,
    string LastLocationMessageId);

/// <summary>
/// Pure reorder guards for RHI-011/012 (B-W04-07). Real-Redis execution blocked on C packages.
/// </summary>
public static class ProjectionGuard
{
    public static bool ShouldApplyState(int storedVersion, int incomingVersion)
        => incomingVersion > storedVersion;

    public static bool ShouldApplyLocation(
        string storedSession, long storedSeq, DateTime storedAt,
        string incomingSession, long incomingSeq, DateTime incomingAt)
    {
        // Different device session: newer capturedAt wins; same session: monotonic sequence wins.
        if (!string.Equals(storedSession, incomingSession, StringComparison.Ordinal))
            return incomingAt > storedAt;
        if (incomingSeq != storedSeq) return incomingSeq > storedSeq;
        return incomingAt > storedAt;
    }
}
