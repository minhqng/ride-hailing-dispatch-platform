namespace Trip.Domain.Pricing;

// Engine-level commercial inputs. Toll/parking/waiting are pass-through
// amounts supplied by future lifecycle integrations; today's quote/create
// paths pass zero and only the engine contract is frozen here. No client
// request field can set these values.
public sealed record PricingInputs(
    string ServiceTier,
    double DistanceMeters,
    double DurationSeconds,
    DateTime RequestedAtUtc,
    long TollMinor = 0,
    long ParkingMinor = 0,
    int WaitingMinutes = 0,
    PromoDefinition? Promo = null,
    string MembershipTier = "BRONZE",
    int MembershipDiscountBps = 0,
    long MembershipMaxDiscountMinor = 0)
{
    public void Validate()
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(ServiceTier);
        if (!double.IsFinite(DistanceMeters) || DistanceMeters < 0)
            throw new ArgumentOutOfRangeException(nameof(DistanceMeters),
                "Route distance must be finite and non-negative.");
        if (!double.IsFinite(DurationSeconds) || DurationSeconds < 0)
            throw new ArgumentOutOfRangeException(nameof(DurationSeconds),
                "Route duration must be finite and non-negative.");
        if (TollMinor < 0 || ParkingMinor < 0 || WaitingMinutes < 0)
            throw new ArgumentOutOfRangeException(nameof(TollMinor),
                "Toll, parking and waiting inputs must not be negative.");
        if (MembershipDiscountBps is < 0 or > 10_000 || MembershipMaxDiscountMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(MembershipDiscountBps),
                "Membership discount must be 0..10000 basis points and a non-negative cap.");
        if (!global::Trip.Domain.Membership.MembershipTier.TryNormalize(MembershipTier, out _))
            throw new ArgumentException("Membership tier is invalid.", nameof(MembershipTier));
    }
}
