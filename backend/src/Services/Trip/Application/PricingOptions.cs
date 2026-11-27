using Trip.Domain.Pricing;

namespace Trip.Application;

// Deployment-owned pricing configuration. Every commercial number is
// server-owned; clients can only send a tier, payment method and promo code.
public sealed class PricingOptions
{
    public const string SectionName = "Pricing";

    public string TableVersion { get; set; } = PricingTable.P1V1;

    public string Region { get; set; } = PricingTable.HanoiRegion;

    public string ValhallaBaseUrl { get; set; } = "http://valhalla:8002";

    public int RouteTimeoutSeconds { get; set; } = 2;

    public int RouteCacheMinutes { get; set; } = 5;

    // Production defaults to fail closed: a routing outage returns
    // ROUTE_UNAVAILABLE instead of silently pricing a straight line. Set true
    // only for an explicitly accepted commercial fallback.
    public bool AllowStraightLineFallback { get; set; }

    // Development defaults to fallback for local development/tests. Set false
    // together with AllowStraightLineFallback=false to exercise production
    // fail-closed behavior in a Development host.
    public bool StraightLineFallbackInDevelopment { get; set; } = true;

    public string ValhallaCostingMotorbike { get; set; } = "motorcycle";

    public string ValhallaCostingCar { get; set; } = "auto";

    public string ValhallaCostingLargeCar { get; set; } = "auto";

    public SurgeOptions Surge { get; set; } = new();

    public TaxOptions Tax { get; set; } = new();

    public CommissionOptions Commission { get; set; } = new();

    public long WaitingPerMinuteMinor { get; set; } = 2_000;

    public long CancellationFeeMinor { get; set; } = 10_000;

    public int CancellationFreeWaitMinutes { get; set; } = 5;

    public List<PromoOptions> Promos { get; set; } = [];

    public void Validate()
    {
        if (!string.Equals(TableVersion, PricingTable.P1V1, StringComparison.Ordinal))
            throw new InvalidOperationException(
                $"Pricing:TableVersion '{TableVersion}' is not supported; expected '{PricingTable.P1V1}'.");
        if (!string.Equals(Region, PricingTable.HanoiRegion, StringComparison.Ordinal))
            throw new InvalidOperationException(
                $"Pricing:Region '{Region}' is not supported; expected '{PricingTable.HanoiRegion}'.");
        if (RouteTimeoutSeconds is < 1 or > 30)
            throw new InvalidOperationException("Pricing:RouteTimeoutSeconds must be 1..30.");
        if (RouteCacheMinutes is < 0 or > 1440)
            throw new InvalidOperationException("Pricing:RouteCacheMinutes must be 0..1440.");
        if (WaitingPerMinuteMinor < 0 || CancellationFeeMinor < 0 ||
            CancellationFreeWaitMinutes < 0)
            throw new InvalidOperationException("Pricing waiting/cancellation values must not be negative.");
        if (Tax.VatRate is < 0 or > 1)
            throw new InvalidOperationException("Pricing:Tax:VatRate must be 0..1.");
        if (Commission.Rate is < 0 or > 1)
            throw new InvalidOperationException("Pricing:Commission:Rate must be 0..1.");
        if (!Enum.TryParse<TaxInclusion>(Tax.Mode, ignoreCase: true, out _))
            throw new InvalidOperationException("Pricing:Tax:Mode must be INCLUDED or EXCLUDED.");
        if (Surge.StartHourLocal is < 0 or > 23 || Surge.EndHourLocalExclusive is < 0 or > 24)
            throw new InvalidOperationException("Pricing:Surge hours must be within 0..24.");
        if (Surge.StartHourLocal == Surge.EndHourLocalExclusive)
            throw new InvalidOperationException("Pricing:Surge window must not be empty.");
        if (Surge.Bps < 0 || Surge.MaxBps is < 0 or > 10_000 || Surge.Bps > 10_000)
            throw new InvalidOperationException("Pricing:Surge basis points are outside 0..10000.");

        var codes = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var promo in Promos)
        {
            var definition = promo.ToDefinition();
            definition.Validate();
            if (!codes.Add(definition.Code))
                throw new InvalidOperationException(
                    $"Pricing:Promos contains duplicate code '{definition.Code}'.");
        }
    }

    public PricingTable ResolveTable()
    {
        var table = PricingTable.HanoiP1V1;
        if (!string.Equals(table.Version, TableVersion, StringComparison.Ordinal))
            throw new InvalidOperationException("Pricing table version mismatch.");
        return table;
    }

    public TaxInclusion ParseTaxInclusion() =>
        Enum.Parse<TaxInclusion>(Tax.Mode, ignoreCase: true);

    public PricingPolicy CreatePolicy(int surgeBps) => new(
        ResolveTable(),
        surgeBps,
        Surge.MaxBps,
        ParseTaxInclusion(),
        Tax.VatRate,
        Commission.Rate,
        WaitingPerMinuteMinor,
        CancellationFeeMinor);

    public SurgeSchedule CreateSurgeSchedule() => new(
        Surge.Enabled, Surge.StartHourLocal, Surge.EndHourLocalExclusive,
        Surge.Bps, Surge.MaxBps);

    public string CostingFor(string serviceTier) => serviceTier switch
    {
        Trip.Domain.TripServiceTier.Motorbike => ValhallaCostingMotorbike,
        Trip.Domain.TripServiceTier.Car => ValhallaCostingCar,
        Trip.Domain.TripServiceTier.LargeCar => ValhallaCostingLargeCar,
        _ => throw new ArgumentException("Unknown service tier.", nameof(serviceTier)),
    };
}

public sealed class SurgeOptions
{
    public bool Enabled { get; set; } = true;

    public int StartHourLocal { get; set; } = 17;

    public int EndHourLocalExclusive { get; set; } = 20;

    // Uplift in basis points: 2000 = +20%.
    public int Bps { get; set; } = 2_000;

    public int MaxBps { get; set; } = 5_000;
}

public sealed class TaxOptions
{
    public string Mode { get; set; } = "INCLUDED";

    public decimal VatRate { get; set; } = 0.08m;
}

public sealed class CommissionOptions
{
    public decimal Rate { get; set; } = 0.20m;
}

public sealed class PromoOptions
{
    public string Code { get; set; } = string.Empty;

    public int Percent { get; set; }

    public long FixedMinor { get; set; }

    public long MaxDiscountMinor { get; set; }

    public long MinSubtotalMinor { get; set; }

    public DateTime? ValidFromUtc { get; set; }

    public DateTime? ValidToUtc { get; set; }

    public bool Active { get; set; } = true;

    public PromoDefinition ToDefinition() => new(
        Code.Trim().ToUpperInvariant(),
        Percent,
        FixedMinor,
        MaxDiscountMinor,
        MinSubtotalMinor,
        ValidFromUtc is { } from
            ? DateTime.SpecifyKind(from, DateTimeKind.Utc)
            : new DateTime(2000, 1, 1, 0, 0, 0, DateTimeKind.Utc),
        ValidToUtc is { } to
            ? DateTime.SpecifyKind(to, DateTimeKind.Utc)
            : new DateTime(2100, 1, 1, 0, 0, 0, DateTimeKind.Utc),
        Active);
}
