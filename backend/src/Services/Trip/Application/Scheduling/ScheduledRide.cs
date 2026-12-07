using Trip.Domain;

namespace Trip.Application.Scheduling;

// Durable Rider intent to start a ride later. This is deliberately NOT a Trip:
// it has its own small status vocabulary, and the worker creates a normal Trip
// through CreateRideHandler when the scheduled time arrives.
public static class ScheduledRideStatus
{
    public const string Pending = "PENDING";
    public const string Dispatched = "DISPATCHED";
    public const string Cancelled = "CANCELLED";
    public const string Failed = "FAILED";
}

public sealed record ScheduledRide(
    Guid ScheduledRideId,
    string RiderId,
    GeoPoint Pickup,
    GeoPoint Dropoff,
    IReadOnlyList<GeoPoint> Stops,
    string ServiceTier,
    string PaymentMethod,
    string? PromoCode,
    DateTime ScheduledAt,
    string Status,
    Guid? TripId,
    int Attempts,
    string? LastError,
    DateTime CreatedAt,
    DateTime UpdatedAt);
