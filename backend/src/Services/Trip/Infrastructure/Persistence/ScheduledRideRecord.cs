using Trip.Application.Scheduling;
using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// One durable Rider intent to create a Trip later. The worker advances only
// this row; it never introduces a new Trip state. trip_id is the canonical Trip
// created at dispatch time.
public sealed class ScheduledRideRecord
{
    public Guid ScheduledRideId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    // Optional client retry identity. Unique per (rider_id, key) when present.
    public string? IdempotencyKey { get; private set; }

    public double PickupLatitude { get; private set; }

    public double PickupLongitude { get; private set; }

    public double DropoffLatitude { get; private set; }

    public double DropoffLongitude { get; private set; }

    // Ordered intermediate stops as jsonb (NULL when the ride has none).
    public string? Stops { get; private set; }

    public string ServiceTier { get; private set; } = TripServiceTier.Default;

    public string PaymentMethod { get; private set; } = TripPaymentMethod.Default;

    public string? PromoCode { get; private set; }

    public DateTime ScheduledAt { get; private set; }

    public string Status { get; private set; } = ScheduledRideStatus.Pending;

    public Guid? TripId { get; private set; }

    public int Attempts { get; private set; }

    public string? LastError { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    private ScheduledRideRecord()
    {
    }

    internal static ScheduledRideRecord Create(ScheduledRide ride, string? idempotencyKey)
    {
        ArgumentNullException.ThrowIfNull(ride);

        return new ScheduledRideRecord
        {
            ScheduledRideId = ride.ScheduledRideId,
            RiderId = ride.RiderId,
            IdempotencyKey = idempotencyKey,
            PickupLatitude = ride.Pickup.Latitude,
            PickupLongitude = ride.Pickup.Longitude,
            DropoffLatitude = ride.Dropoff.Latitude,
            DropoffLongitude = ride.Dropoff.Longitude,
            Stops = RideStopsJson.Serialize(ride.Stops),
            ServiceTier = ride.ServiceTier,
            PaymentMethod = ride.PaymentMethod,
            PromoCode = ride.PromoCode,
            ScheduledAt = ride.ScheduledAt,
            Status = ride.Status,
            TripId = ride.TripId,
            Attempts = ride.Attempts,
            LastError = ride.LastError,
            CreatedAt = ride.CreatedAt,
            UpdatedAt = ride.UpdatedAt,
        };
    }

    // Claim step: consume one attempt while the row is still PENDING.
    internal void RecordAttempt(DateTime nowUtc)
    {
        Attempts += 1;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
    }

    internal void MarkDispatched(Guid tripId, DateTime nowUtc)
    {
        Status = ScheduledRideStatus.Dispatched;
        TripId = tripId;
        LastError = null;
        UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
    }

    public ScheduledRide ToDomain() => new(
        ScheduledRideId,
        RiderId,
        new GeoPoint(PickupLatitude, PickupLongitude),
        new GeoPoint(DropoffLatitude, DropoffLongitude),
        RideStopsJson.Deserialize(Stops),
        ServiceTier,
        PaymentMethod,
        PromoCode,
        ScheduledAt,
        Status,
        TripId,
        Attempts,
        LastError,
        CreatedAt,
        UpdatedAt);
}
