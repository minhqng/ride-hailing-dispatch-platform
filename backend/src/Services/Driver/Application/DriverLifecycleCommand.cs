using Driver.Domain;

namespace Driver.Application;

/// <summary>
/// Authenticated mobile command identity. This is durable Driver-owned
/// ordering evidence, separate from both the aggregate version and Redis
/// location freshness metadata.
/// </summary>
public sealed record DriverLifecycleCommand(
    string DriverId,
    string DeviceSessionId,
    long SequenceNo,
    string MessageId,
    long SessionEpoch = 0);

public sealed record GoOnlineRequest(
    string DriverId,
    LocationSample Location,
    long SessionEpoch = 0);
