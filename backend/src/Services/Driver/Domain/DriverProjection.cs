namespace Driver.Domain;

/// <summary>
/// Derived projection metadata. Redis shape only; never authority.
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
/// Pure reorder guards mirroring the ordering predicates inside the atomic Redis function.
/// The function itself is the distributed authority. Corrupt stored metadata is not
/// representable here; the function degrades safely on it server-side.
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
