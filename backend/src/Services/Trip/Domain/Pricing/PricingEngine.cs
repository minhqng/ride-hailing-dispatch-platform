namespace Trip.Domain.Pricing;

// Pure, deterministic pricing engine. It has no clock, HTTP, database or
// configuration source: callers resolve the table, surge bucket and promo,
// pass integer-friendly inputs, and receive an additive breakdown.
public static class PricingEngine
{
    public const MidpointRounding Rounding = MidpointRounding.AwayFromZero;

    public static PricingResult Calculate(PricingPolicy policy, PricingInputs inputs)
    {
        ArgumentNullException.ThrowIfNull(policy);
        ArgumentNullException.ThrowIfNull(inputs);
        policy.Validate();
        inputs.Validate();

        var tier = policy.Table.Tier(inputs.ServiceTier);
        var distanceKm = (decimal)inputs.DistanceMeters / 1000m;
        var durationMinutes = (decimal)inputs.DurationSeconds / 60m;

        var baseMinor = tier.BaseMinor;
        var distanceMinor = RoundMinor(
            Math.Max(0m, distanceKm - (decimal)tier.IncludedKilometers) * tier.PerKilometerMinor);
        var timeMinor = RoundMinor(durationMinutes * tier.PerMinuteMinor);
        var bookingMinor = tier.BookingMinor;

        var subtotal = checked(baseMinor + distanceMinor + timeMinor + bookingMinor);

        // Surge is an uplift over the fare lines only, never tolls/parking.
        var effectiveSurgeBps = Math.Min(policy.SurgeBps, policy.MaxSurgeBps);
        var surgeMinor = RoundMinor(subtotal * effectiveSurgeBps / 10_000m);
        var rideGross = subtotal + surgeMinor;

        var promoApplied = false;
        var promoDiscount = 0L;
        if (inputs.Promo is { } promo && promo.IsActiveAt(inputs.RequestedAtUtc) &&
            subtotal >= promo.MinSubtotalMinor)
        {
            promoDiscount = promo.DiscountFor(rideGross);
            promoApplied = true;
        }

        // Membership discount is applied AFTER promo and BEFORE the minimum
        // fare clamp. It never reduces pass-through tolls/parking/waiting.
        var afterPromo = Math.Max(0, rideGross - promoDiscount);
        var membershipDiscount = 0L;
        if (inputs.MembershipDiscountBps > 0 && afterPromo > 0)
        {
            membershipDiscount = RoundMinor(
                afterPromo * inputs.MembershipDiscountBps / 10_000m);
            if (inputs.MembershipMaxDiscountMinor > 0 &&
                membershipDiscount > inputs.MembershipMaxDiscountMinor)
                membershipDiscount = inputs.MembershipMaxDiscountMinor;
            if (membershipDiscount > afterPromo) membershipDiscount = afterPromo;
        }

        var afterMembership = Math.Max(0, afterPromo - membershipDiscount);
        var minFareAdjustment = Math.Max(0, tier.MinimumFareMinor - afterMembership);
        var waitingMinor = checked((long)inputs.WaitingMinutes * policy.WaitingPerMinuteMinor);
        var preTax = checked(
            afterMembership + minFareAdjustment +
            inputs.TollMinor + inputs.ParkingMinor + waitingMinor);

        var taxMinor = policy.TaxInclusion == TaxInclusion.Included
            ? RoundMinor(preTax * policy.VatRate / (1m + policy.VatRate))
            : RoundMinor(preTax * policy.VatRate);

        var total = policy.TaxInclusion == TaxInclusion.Excluded
            ? preTax + taxMinor
            : preTax;

        // Commission is charged on the tax-exclusive rider amount:
        //   Included VAT -> total - tax
        //   Excluded VAT -> total - tax (the tax that was added on top)
        var commissionBase = total - taxMinor;
        var commission = RoundMinor(commissionBase * policy.CommissionRate);
        var driverNet = Math.Max(0, commissionBase - commission);

        var membershipTier = string.IsNullOrWhiteSpace(inputs.MembershipTier)
            ? global::Trip.Domain.Membership.MembershipTier.Bronze
            : inputs.MembershipTier.Trim().ToUpperInvariant();

        var result = new PricingResult(
            policy.Table.Version,
            policy.Table.Currency,
            inputs.ServiceTier,
            baseMinor,
            distanceMinor,
            timeMinor,
            bookingMinor,
            inputs.TollMinor,
            inputs.ParkingMinor,
            waitingMinor,
            subtotal,
            minFareAdjustment,
            surgeMinor,
            effectiveSurgeBps,
            promoApplied ? inputs.Promo?.Code : null,
            promoDiscount,
            promoApplied,
            membershipTier,
            membershipDiscount,
            taxMinor,
            policy.TaxInclusion,
            commission,
            driverNet,
            total,
            inputs.DistanceMeters,
            inputs.DurationSeconds);

        result.ValidateAdditive();
        return result;
    }

    private static long RoundMinor(decimal value) =>
        (long)decimal.Round(value, 0, Rounding);
}
