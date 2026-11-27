namespace Trip.Domain.Pricing;

// A versioned, region-scoped fare table. Money is ALWAYS integer VND minor
// units (dong); distance/duration inputs are doubles but every monetary
// component is rounded once to a whole dong by PricingEngine.
//
// Version "p1-v1" is the first production-shaped table. The older
// P0FarePolicy values are kept only as frozen legacy fixtures; production
// CreateRide/quote traffic uses this table.
public sealed record TierPricing(
    string ServiceTier,
    long BaseMinor,
    double IncludedKilometers,
    long PerKilometerMinor,
    long PerMinuteMinor,
    long BookingMinor,
    long MinimumFareMinor)
{
    public void Validate()
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(ServiceTier);
        if (BaseMinor < 0 || PerKilometerMinor < 0 || PerMinuteMinor < 0 ||
            BookingMinor < 0 || MinimumFareMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(BaseMinor), "Pricing table amounts must not be negative.");
        if (!double.IsFinite(IncludedKilometers) || IncludedKilometers < 0)
            throw new ArgumentOutOfRangeException(nameof(IncludedKilometers),
                "Included distance must be finite and non-negative.");
    }
}

public sealed record PricingTable(
    string Version,
    string Region,
    string Currency,
    IReadOnlyDictionary<string, TierPricing> Tiers)
{
    public const string P1V1 = "p1-v1";
    public const string HanoiRegion = "HANOI";

    public static PricingTable HanoiP1V1 { get; } = CreateHanoiP1V1();

    private static PricingTable CreateHanoiP1V1()
    {
        var tiers = new Dictionary<string, TierPricing>(StringComparer.Ordinal)
        {
            ["MOTORBIKE"] = new(
                "MOTORBIKE", BaseMinor: 12_000, IncludedKilometers: 1.0,
                PerKilometerMinor: 10_000, PerMinuteMinor: 300,
                BookingMinor: 2_000, MinimumFareMinor: 20_000),
            ["CAR"] = new(
                "CAR", BaseMinor: 25_000, IncludedKilometers: 1.0,
                PerKilometerMinor: 15_000, PerMinuteMinor: 500,
                BookingMinor: 5_000, MinimumFareMinor: 55_000),
            ["LARGE_CAR"] = new(
                "LARGE_CAR", BaseMinor: 35_000, IncludedKilometers: 1.0,
                PerKilometerMinor: 20_000, PerMinuteMinor: 700,
                BookingMinor: 5_000, MinimumFareMinor: 85_000),
        };

        return new PricingTable(P1V1, HanoiRegion, "VND", tiers);
    }

    public TierPricing Tier(string serviceTier)
    {
        if (!Tiers.TryGetValue(serviceTier, out var tier))
            throw new ArgumentException($"Unknown service tier '{serviceTier}'.", nameof(serviceTier));
        return tier;
    }

    public void Validate()
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(Version);
        ArgumentException.ThrowIfNullOrWhiteSpace(Region);
        ArgumentException.ThrowIfNullOrWhiteSpace(Currency);
        if (Tiers.Count == 0) throw new ArgumentException("Pricing table has no tiers.");
        foreach (var tier in Tiers.Values) tier.Validate();
    }
}
