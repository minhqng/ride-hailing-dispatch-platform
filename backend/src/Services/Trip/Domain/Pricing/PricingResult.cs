namespace Trip.Domain.Pricing;

// Additive fare breakdown. Every amount is integer VND minor units (dong).
//
// Rounding rule (single, explicit): every fractional monetary component
// (distance, time, surge, promo, tax, commission) is rounded HALF AWAY FROM
// ZERO to the nearest whole dong. There is no second/global rounding step, so
// the components add exactly to TotalMinor:
//
//   Total = Base + Distance + Time + Booking + Toll + Parking + Waiting
//         + MinFareAdjustment + Surge - PromoDiscount - MembershipDiscount
//         + (Tax when TaxInclusion.Excluded)
//
// Membership discount is applied after promo and before the minimum-fare
// clamp. Tax is informational when included in the rider total. Commission is
// charged on the pre-tax rider amount (Total - Tax), and DriverNet is that
// pre-tax amount minus commission. Tolls/parking/waiting are currently
// engine-level hooks with no lifecycle source in this slice.
public sealed record PricingResult(
    string PriceVersion,
    string Currency,
    string ServiceTier,
    long BaseMinor,
    long DistanceMinor,
    long TimeMinor,
    long BookingMinor,
    long TollMinor,
    long ParkingMinor,
    long WaitingMinor,
    long SubtotalMinor,
    long MinFareAdjustmentMinor,
    long SurgeMinor,
    int SurgeBps,
    string? PromoCode,
    long PromoDiscountMinor,
    bool PromoApplied,
    string MembershipTier,
    long MembershipDiscountMinor,
    long TaxMinor,
    TaxInclusion TaxInclusion,
    long CommissionMinor,
    long DriverNetMinor,
    long TotalMinor,
    double DistanceMeters,
    double DurationSeconds)
{
    public decimal SurgeMultiplier => 1m + SurgeBps / 10_000m;

    public long PreTaxTotalMinor => TotalMinor - TaxMinor;

    public void ValidateAdditive()
    {
        var expected = checked(
            BaseMinor + DistanceMinor + TimeMinor + BookingMinor +
            TollMinor + ParkingMinor + WaitingMinor + MinFareAdjustmentMinor +
            SurgeMinor - PromoDiscountMinor - MembershipDiscountMinor +
            (TaxInclusion == global::Trip.Domain.Pricing.TaxInclusion.Excluded ? TaxMinor : 0));

        if (expected != TotalMinor)
            throw new InvalidOperationException(
                $"Pricing breakdown is not additive ({expected} != {TotalMinor}).");
    }
}
