using Trip.Domain.Membership;
using Trip.Domain.Pricing;

namespace Trip.Domain;

// Frozen fare attached to a Trip by Trip policy (docs/00 §2.2, §4.3; docs/01 §1.1).
//
// Canonical facts: the snapshot is owned/frozen by Trip policy, becomes the
// canonical fare basis for the Trip after freeze, never mutates afterwards,
// and Ride Rescue later preserves the same snapshot. Pricing is deterministic
// for the same price version/table, route metrics and commercial inputs.
//
// Representation is an IMPLEMENTATION DECISION (canonical docs freeze no final
// formula or currency system): integer minor units avoid float/double money
// error and map exactly to PostgreSQL bigint. The VND baseline follows the
// existing executable TripSnapshot fixtures, not a canonical currency freeze.
//
// Legacy rows created before p1-v1 carry only AmountMinor/Currency/
// PriceVersion/FrozenAt. All breakdown fields default to zero and
// HasBreakdown is false; readers must render them with the explicit legacy
// fallback rather than inventing components.
public sealed record FareSnapshot
{
    public const string TaxModeIncluded = "INCLUDED";
    public const string TaxModeExcluded = "EXCLUDED";
    public const string DistanceSourceStraightLine = "STRAIGHT_LINE";
    public const string DistanceSourceValhalla = "VALHALLA";
    public const string DistanceSourceLegacy = "LEGACY";
    public const string MembershipTierBronze = "BRONZE";

    // Deterministic monetary amount in minor units (e.g. VND dong, no subunit).
    // For p1-v1 this equals TotalMinor and includes any excluded tax.
    public long AmountMinor { get; init; }

    // Implementation baseline: "VND" per existing fixtures. Not canonical.
    public string Currency { get; init; }

    // Identity of the pricing/policy version that produced this snapshot.
    public string PriceVersion { get; init; }

    public DateTime FrozenAt { get; init; }

    // Route metrics used by the frozen price. Zero/legacy rows have no route.
    public double DistanceMeters { get; init; }

    public double DurationSeconds { get; init; }

    public string DistanceSource { get; init; } = DistanceSourceLegacy;

    public string? RouteHash { get; init; }

    // Additive fare breakdown (p1-v1). All amounts are integer dong.
    public long BaseMinor { get; init; }

    public long DistanceMinor { get; init; }

    public long TimeMinor { get; init; }

    public long BookingMinor { get; init; }

    public long TollMinor { get; init; }

    public long ParkingMinor { get; init; }

    public long WaitingMinor { get; init; }

    public long SubtotalMinor { get; init; }

    public long MinFareAdjustmentMinor { get; init; }

    public long SurgeMinor { get; init; }

    public int SurgeBps { get; init; }

    public string? PromoCode { get; init; }

    public long PromoDiscountMinor { get; init; }

    public string MembershipTier { get; init; } = MembershipTierBronze;

    public long MembershipDiscountMinor { get; init; }

    public long TaxMinor { get; init; }

    public string TaxMode { get; init; } = TaxModeIncluded;

    public long CommissionMinor { get; init; }

    public long DriverNetMinor { get; init; }

    public FareSnapshot(long amountMinor, string currency, string priceVersion, DateTime frozenAtUtc)
    {
        if (amountMinor < 0)
        {
            throw new ArgumentOutOfRangeException(
                nameof(amountMinor), amountMinor, "Fare amount must not be negative.");
        }

        ArgumentException.ThrowIfNullOrWhiteSpace(currency);
        ArgumentException.ThrowIfNullOrWhiteSpace(priceVersion);

        if (currency.Length > 8)
        {
            throw new ArgumentException("Currency code must be at most 8 characters.", nameof(currency));
        }

        if (priceVersion.Length > 32)
        {
            throw new ArgumentException("Price version must be at most 32 characters.", nameof(priceVersion));
        }

        AmountMinor = amountMinor;
        Currency = currency;
        PriceVersion = priceVersion;
        FrozenAt = DateTime.SpecifyKind(frozenAtUtc, DateTimeKind.Utc);
    }

    public bool HasBreakdown =>
        BaseMinor != 0 || DistanceMinor != 0 || TimeMinor != 0 || BookingMinor != 0 ||
        TollMinor != 0 || ParkingMinor != 0 || WaitingMinor != 0 ||
        SubtotalMinor != 0 || MinFareAdjustmentMinor != 0 || SurgeMinor != 0 ||
        PromoDiscountMinor != 0 || TaxMinor != 0 || CommissionMinor != 0 ||
        DriverNetMinor != 0 || MembershipDiscountMinor != 0 ||
        DistanceMeters != 0 || DurationSeconds != 0;

    // Compatibility projection: legacy rows expose their single frozen amount
    // as the base component, with no invented distance/time/tax lines.
    public PricingBreakdownView BreakdownView() => HasBreakdown
        ? new PricingBreakdownView(
            PriceVersion, Currency, BaseMinor, DistanceMinor, TimeMinor, BookingMinor,
            TollMinor, ParkingMinor, WaitingMinor, SubtotalMinor, MinFareAdjustmentMinor,
            SurgeMinor, SurgeBps, PromoCode, PromoDiscountMinor, TaxMinor, TaxMode,
            CommissionMinor, DriverNetMinor, AmountMinor, DistanceMeters, DurationSeconds,
            DistanceSource, MembershipTier, MembershipDiscountMinor)
        : new PricingBreakdownView(
            PriceVersion, Currency, AmountMinor, 0, 0, 0, 0, 0, 0, AmountMinor, 0,
            0, 0, null, 0, 0, TaxModeIncluded, 0, AmountMinor, AmountMinor, 0, 0,
            DistanceSourceLegacy, global::Trip.Domain.Membership.MembershipTier.Bronze, 0);

    public long EffectiveDriverNetMinor =>
        HasBreakdown ? DriverNetMinor : AmountMinor;

    public static FareSnapshot FromPricing(PricingResult pricing, DateTime frozenAtUtc)
    {
        ArgumentNullException.ThrowIfNull(pricing);
        pricing.ValidateAdditive();

        var taxMode = pricing.TaxInclusion == TaxInclusion.Included
            ? TaxModeIncluded
            : TaxModeExcluded;

        var snapshot = new FareSnapshot(
            pricing.TotalMinor, pricing.Currency, pricing.PriceVersion, frozenAtUtc)
        {
            DistanceMeters = pricing.DistanceMeters,
            DurationSeconds = pricing.DurationSeconds,
            BaseMinor = pricing.BaseMinor,
            DistanceMinor = pricing.DistanceMinor,
            TimeMinor = pricing.TimeMinor,
            BookingMinor = pricing.BookingMinor,
            TollMinor = pricing.TollMinor,
            ParkingMinor = pricing.ParkingMinor,
            WaitingMinor = pricing.WaitingMinor,
            SubtotalMinor = pricing.SubtotalMinor,
            MinFareAdjustmentMinor = pricing.MinFareAdjustmentMinor,
            SurgeMinor = pricing.SurgeMinor,
            SurgeBps = pricing.SurgeBps,
            PromoCode = pricing.PromoCode,
            PromoDiscountMinor = pricing.PromoDiscountMinor,
            MembershipTier = pricing.MembershipTier,
            MembershipDiscountMinor = pricing.MembershipDiscountMinor,
            TaxMinor = pricing.TaxMinor,
            TaxMode = taxMode,
            CommissionMinor = pricing.CommissionMinor,
            DriverNetMinor = pricing.DriverNetMinor,
        };

        snapshot.ValidateBreakdown();
        return snapshot;
    }

    // Persistence reconstruction: validates the additive invariant for
    // p1-v1 rows, while legacy rows remain readable.
    public void ValidateBreakdown()
    {
        if (!HasBreakdown) return;

        if (BaseMinor < 0 || DistanceMinor < 0 || TimeMinor < 0 || BookingMinor < 0 ||
            TollMinor < 0 || ParkingMinor < 0 || WaitingMinor < 0 || SubtotalMinor < 0 ||
            MinFareAdjustmentMinor < 0 || SurgeMinor < 0 || PromoDiscountMinor < 0 ||
            MembershipDiscountMinor < 0 ||
            TaxMinor < 0 || CommissionMinor < 0 || DriverNetMinor < 0 ||
            DistanceMeters < 0 || DurationSeconds < 0)
            throw new ArgumentException("Fare breakdown contains a negative amount.");

        if (TaxMode is not (TaxModeIncluded or TaxModeExcluded))
            throw new ArgumentException("Fare breakdown tax mode is invalid.");
        if (!global::Trip.Domain.Membership.MembershipTier.TryNormalize(MembershipTier, out _))
            throw new ArgumentException("Fare breakdown membership tier is invalid.");

        var expected = checked(
            BaseMinor + DistanceMinor + TimeMinor + BookingMinor +
            TollMinor + ParkingMinor + WaitingMinor + MinFareAdjustmentMinor +
            SurgeMinor - PromoDiscountMinor - MembershipDiscountMinor +
            (TaxMode == TaxModeExcluded ? TaxMinor : 0));

        if (expected != AmountMinor)
            throw new ArgumentException(
                $"Fare breakdown is not additive ({expected} != {AmountMinor}).");
    }
}

// Read-only compatibility shape for API projections so legacy and p1-v1 rows
// share one response contract without mutating the stored snapshot.
public sealed record PricingBreakdownView(
    string PriceVersion,
    string Currency,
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
    long TaxMinor,
    string TaxMode,
    long CommissionMinor,
    long DriverNetMinor,
    long TotalMinor,
    double DistanceMeters,
    double DurationSeconds,
    string DistanceSource,
    string MembershipTier,
    long MembershipDiscountMinor)
{
    public decimal SurgeMultiplier => 1m + SurgeBps / 10_000m;
}
