namespace Driver.Domain;

/// <summary>
/// Location sample input (B-W04-03). Field set follows B-W02-02 contract.
/// Validation is structural only; freshness thresholds versioned later.
/// </summary>
public sealed record LocationSample(
    string MessageId,
    string DeviceSessionId,
    long SequenceNo,
    DateTime CapturedAt,
    double Lat,
    double Lon,
    double? AccuracyMeters);

/// <summary>
/// Pure structural validator (B-W04-03). No status mutation, no projection write.
/// </summary>
public static class LocationValidator
{
    public static bool IsValid(LocationSample s)
    {
        if (string.IsNullOrWhiteSpace(s.MessageId)) return false;
        if (string.IsNullOrWhiteSpace(s.DeviceSessionId)) return false;
        if (s.SequenceNo < 0) return false;
        if (s.CapturedAt == default) return false;
        if (double.IsNaN(s.Lat) || double.IsInfinity(s.Lat)) return false;
        if (double.IsNaN(s.Lon) || double.IsInfinity(s.Lon)) return false;
        if (s.Lat < -90 || s.Lat > 90) return false;
        if (s.Lon < -180 || s.Lon > 180) return false;
        return true;
    }
}

/// <summary>
/// Duplicate message identity guard (B-W04-04). Same messageId → safe no-op.
///
/// PROCESS-LOCAL OPTIMIZATION ONLY, not correctness authority: this instance
/// suppresses duplicate handling inside one process. Distributed
/// replay/reorder authority lives in the server-side projection guard
/// (<see cref="ProjectionGuard"/> + the atomic Redis function), which applies
/// per-key regardless of which process delivers the packet. Thread-safe for
/// shared/singleton lifetimes.
/// </summary>
public sealed class LocationDedup
{
    private readonly HashSet<string> _seen = new(StringComparer.Ordinal);
    private readonly object _gate = new();

    public bool TryAdd(string messageId)
    {
        lock (_gate)
        {
            return _seen.Add(messageId);
        }
    }
}
