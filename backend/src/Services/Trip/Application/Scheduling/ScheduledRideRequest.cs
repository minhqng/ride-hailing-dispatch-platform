using Trip.Domain;

namespace Trip.Application.Scheduling;

// Raw, auth-independent ride intent for a scheduled ride. Validation and
// normalization live in ScheduledRideService so both the endpoint and tests
// exercise one implementation.
public sealed record ScheduledRideRequest(
    double PickupLatitude,
    double PickupLongitude,
    double DropoffLatitude,
    double DropoffLongitude,
    IReadOnlyList<GeoPoint>? Stops,
    string? ServiceTier,
    string? PaymentMethod,
    string? PromoCode,
    DateTime? ScheduledAt);
