namespace Trip.Application;

/// <summary>
/// Server-owned offer window (RHI-021, docs/01 §6.6-6.7).
///
/// The only start time accepted here is Driver's authoritative
/// <c>reservedAt</c>; the only clock is the Trip host's. A client countdown is
/// presentation only and never reaches this policy. The resulting expiry is
/// enforced by the current-offer projection, Reject/Expire, and Driver Accept.
/// </summary>
public sealed record DriverOfferPolicy(int TtlSeconds)
{
    public const int DefaultTtlSeconds = 30;
    public const int MaxTtlSeconds = 300;

    public static DriverOfferPolicy FromConfiguration(IConfiguration configuration) =>
        int.TryParse(configuration["DriverOffer:TtlSeconds"], out var seconds) &&
        seconds is >= 1 and <= MaxTtlSeconds
            ? new(seconds)
            : new(DefaultTtlSeconds);

    public DateTime ExpiresAt(DateTime reservedAtUtc) =>
        DateTime.SpecifyKind(reservedAtUtc, DateTimeKind.Utc).AddSeconds(TtlSeconds);

    public bool IsExpired(DateTime nowUtc, DateTime expiresAtUtc) =>
        DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc) >=
        DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc);

    /// <summary>Stable, server-issued Accept lineage for one offer generation.</summary>
    public static string CorrelationId(Guid reservationId) => "offer:" + reservationId.ToString("D");
}

public enum DriverOfferProjectionState { None, Current, Expired }

/// <summary>
/// Pure projection decision: only Driver's exact RESERVED assignment plus the
/// matching Trip row in DRIVER_RESERVED is a current offer. No caller field can
/// substitute for either authority.
/// </summary>
public static class DriverOfferProjection
{
    public static DriverOfferProjectionState Evaluate(
        string? assignmentDriverId,
        string? assignmentStatus,
        Guid? assignmentTripId,
        Guid? assignmentReservationId,
        int? assignmentRound,
        Guid requestedTripId,
        string actorDriverId,
        string? tripState,
        string? tripDriverId,
        Guid? tripReservationId,
        int tripRound,
        DateTime nowUtc,
        DateTime expiresAtUtc)
    {
        if (!string.Equals(assignmentStatus, "RESERVED", StringComparison.Ordinal) ||
            assignmentTripId != requestedTripId ||
            assignmentReservationId is null || assignmentRound is null ||
            !string.Equals(assignmentDriverId, actorDriverId, StringComparison.Ordinal))
            return DriverOfferProjectionState.None;

        if (!string.Equals(tripState, "DRIVER_RESERVED", StringComparison.Ordinal) ||
            !string.Equals(tripDriverId, actorDriverId, StringComparison.Ordinal) ||
            tripReservationId != assignmentReservationId || tripRound != assignmentRound)
            return DriverOfferProjectionState.None;

        return DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc) >=
            DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc)
            ? DriverOfferProjectionState.Expired
            : DriverOfferProjectionState.Current;
    }
}
