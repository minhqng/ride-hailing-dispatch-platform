using Trip.Domain;

namespace Trip.Application.Scheduling;

public sealed record ScheduledRideCreateResult(
    ScheduledRide? Ride, bool Replayed, string? ValidationMessage)
{
    public static ScheduledRideCreateResult Created(ScheduledRide ride) => new(ride, false, null);

    public static ScheduledRideCreateResult Replay(ScheduledRide ride) => new(ride, true, null);

    public static ScheduledRideCreateResult Invalid(string message) => new(null, false, message);
}

// Application service behind the Rider endpoints. Ownership and window
// validation are enforced here, not in the HTTP layer, so they cannot be
// bypassed by a second caller.
public sealed class ScheduledRideService(IScheduledRideStore store)
{
    public async Task<ScheduledRideCreateResult> CreateAsync(
        string riderId,
        ScheduledRideRequest request,
        string? idempotencyKey,
        DateTime nowUtc,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(riderId) || riderId.Length > 128)
        {
            return ScheduledRideCreateResult.Invalid("Rider identity is invalid.");
        }

        string? normalizedKey = null;
        if (!string.IsNullOrWhiteSpace(idempotencyKey))
        {
            if (!IdempotencyKeyValidator.TryValidate(
                    idempotencyKey, out var key, out var keyError))
            {
                return ScheduledRideCreateResult.Invalid(
                    keyError ?? "Idempotency-Key is invalid.");
            }

            normalizedKey = key;
        }

        GeoPoint pickup;
        GeoPoint dropoff;
        IReadOnlyList<GeoPoint> stops;
        try
        {
            pickup = new GeoPoint(request.PickupLatitude, request.PickupLongitude);
            dropoff = new GeoPoint(request.DropoffLatitude, request.DropoffLongitude);
            stops = TripStops.Validate(request.Stops, pickup, dropoff);
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
        {
            return ScheduledRideCreateResult.Invalid(ex.Message);
        }

        if (!TripServiceTier.TryNormalize(request.ServiceTier, out var serviceTier))
        {
            return ScheduledRideCreateResult.Invalid(
                "Service tier must be MOTORBIKE, CAR or LARGE_CAR.");
        }

        if (!TripPaymentMethod.TryNormalize(request.PaymentMethod, out var paymentMethod))
        {
            return ScheduledRideCreateResult.Invalid(
                "Payment method must be CASH, CARD or WALLET.");
        }

        if (!ScheduledRidePolicy.TryNormalizeScheduledAt(
                request.ScheduledAt, nowUtc, out var scheduledAt, out var windowError))
        {
            return ScheduledRideCreateResult.Invalid(windowError!);
        }

        var promoCode = string.IsNullOrWhiteSpace(request.PromoCode)
            ? null
            : request.PromoCode.Trim();
        if (promoCode is { Length: > ScheduledRidePolicy.MaxPromoCodeLength })
        {
            return ScheduledRideCreateResult.Invalid(
                $"promoCode must be at most {ScheduledRidePolicy.MaxPromoCodeLength} characters.");
        }

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        if (normalizedKey is not null)
        {
            var existing = await store.FindByIdempotencyKeyAsync(
                riderId, normalizedKey, cancellationToken).ConfigureAwait(false);
            if (existing is not null)
            {
                return ScheduledRideCreateResult.Replay(existing);
            }
        }

        var ride = new ScheduledRide(
            Guid.NewGuid(),
            riderId,
            pickup,
            dropoff,
            stops,
            serviceTier,
            paymentMethod,
            promoCode,
            scheduledAt,
            ScheduledRideStatus.Pending,
            TripId: null,
            Attempts: 0,
            LastError: null,
            now,
            now);

        var stored = await store.AddAsync(ride, normalizedKey, cancellationToken)
            .ConfigureAwait(false);

        return stored.ScheduledRideId == ride.ScheduledRideId
            ? ScheduledRideCreateResult.Created(stored)
            : ScheduledRideCreateResult.Replay(stored);
    }

    public Task<IReadOnlyList<ScheduledRide>> ListAsync(
        string riderId, CancellationToken cancellationToken = default) =>
        store.ListActiveAsync(riderId, ScheduledRidePolicy.ListLimit, cancellationToken);

    public Task<ScheduledRideCancelStatus> CancelAsync(
        Guid scheduledRideId,
        string riderId,
        DateTime nowUtc,
        CancellationToken cancellationToken = default) =>
        store.CancelAsync(scheduledRideId, riderId, nowUtc, cancellationToken);
}
