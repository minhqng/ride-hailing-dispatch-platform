namespace Driver.Infrastructure.Persistence;

/// <summary>
/// Driver status vocabulary owned by the Driver service (W6).
/// Stored uppercase; maps 1:1 to <see cref="Domain.DriverStatus"/>.
/// </summary>
public static class DriverRowStatuses
{
    public const string Offline = "OFFLINE";
    public const string Available = "AVAILABLE";
    public const string Reserved = "RESERVED";
    public const string OnTrip = "ON_TRIP";
}

/// <summary>
/// One authoritative Driver row (docs/01 §3.1). The single-row
/// <c>FOR UPDATE</c> lock on this table is the W6 contention control;
/// the row carries the current reservation identity (R, T) and the
/// monotonic version. No cross-service FK by design: Matching/Trip rows
/// are reached through explicit contracts, never through this context.
/// </summary>
public sealed class DriverRecord
{
    public string DriverId { get; private set; } = string.Empty;

    public string Status { get; private set; } = DriverRowStatuses.Offline;

    public int Version { get; private set; }

    public Guid? ReservationId { get; private set; }

    public Guid? ReservedTripId { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    // Durable mobile lifecycle fence. These values are established only by a
    // successful GoOnline command and advanced by a same-session GoOffline
    // command. They are not location-projection metadata and never mint a
    // Driver version; they let the authoritative transaction reject a delayed
    // lifecycle command before it can overwrite a newer state.
    public string? LifecycleSessionId { get; private set; }

    public long? LifecycleSequenceNo { get; private set; }

    public string? LifecycleMessageId { get; private set; }

    public DateTime? LifecycleCapturedAt { get; private set; }

    public string? LifecycleCommand { get; private set; }

    // EF Core materialization only.
    private DriverRecord()
    {
    }

    public static DriverRecord Create(
        string driverId,
        string status,
        int version,
        Guid? reservationId,
        Guid? reservedTripId,
        DateTime nowUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);

        return new DriverRecord
        {
            DriverId = driverId,
            Status = status,
            Version = version,
            ReservationId = reservationId,
            ReservedTripId = reservedTripId,
            CreatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
            UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
        };
    }

    /// <summary>
    /// Test/seed helper: an AVAILABLE driver at a known version with no
    /// reservation identity. Production rows are created through the same
    /// shape (future GoOnline paths own their transitions; W6 never
    /// invents availability).
    /// </summary>
    public static DriverRecord Available(string driverId, int version, DateTime nowUtc) =>
        Create(driverId, DriverRowStatuses.Available, version, null, null, nowUtc);
}
