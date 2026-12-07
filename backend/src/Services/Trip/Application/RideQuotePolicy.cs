using Trip.Domain;
using Trip.Domain.Pricing;

namespace Trip.Application;

// Server-owned quote snapshot. A quote is now a real, short-lived price lock:
// CreateRide redeems its frozen snapshot after validating owner, expiry,
// route hash, tier, payment method and promo. QuoteVersion "quote-v2" marks
// the locked contract; old advisory quote-v1 IDs are never persisted by this
// code.
public sealed record RideQuote(
    Guid QuoteId,
    FareSnapshot Fare,
    double DistanceKm,
    int EtaMinutes,
    DateTime ExpiresAt,
    string QuoteVersion)
{
    public string ServiceTier { get; init; } = TripServiceTier.Default;

    public string PaymentMethod { get; init; } = TripPaymentMethod.Default;

    public string? PromoCode { get; init; }

    public string RouteHash { get; init; } = string.Empty;

    public string DistanceSource { get; init; } = FareSnapshot.DistanceSourceLegacy;

    // Ordered intermediate stops priced into this quote. Empty when absent.
    public IReadOnlyList<GeoPoint> Stops { get; init; } = Array.Empty<GeoPoint>();

    public PricingBreakdownView Pricing => Fare.BreakdownView();
}

// Synchronous, straight-line quote factory kept for pure unit proofs and
// deterministic tooling. Production HTTP uses TripPricingService, which
// resolves Valhalla/fallback policy and deployment-owned surge/promo config.
public static class RideQuotePolicy
{
    public const string QuoteVersion = "quote-v2";

    public static readonly TimeSpan Ttl = TimeSpan.FromMinutes(5);

    public const double AssumedAverageSpeedKmPerHour = 25.0;

    public const int MinimumEtaMinutes = 1;

    public static bool TryCreate(
        double? pickupLatitude,
        double? pickupLongitude,
        double? dropoffLatitude,
        double? dropoffLongitude,
        DateTime nowUtc,
        out RideQuote quote,
        out string? validationError) =>
        TryCreate(pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude,
            nowUtc, null, null, out quote, out validationError);

    public static bool TryCreate(
        double? pickupLatitude,
        double? pickupLongitude,
        double? dropoffLatitude,
        double? dropoffLongitude,
        DateTime nowUtc,
        string? serviceTier,
        string? paymentMethod,
        out RideQuote quote,
        out string? validationError,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        quote = null!;
        validationError = null;

        if (!TripServiceTier.TryNormalize(serviceTier, out var tier))
        {
            validationError = "Unknown service tier.";
            return false;
        }

        if (!TripPaymentMethod.TryNormalize(paymentMethod, out var payment))
        {
            validationError = "Unknown payment method.";
            return false;
        }

        if (pickupLatitude is null || pickupLongitude is null ||
            dropoffLatitude is null || dropoffLongitude is null)
        {
            validationError = "Pickup and dropoff latitude/longitude are required.";
            return false;
        }

        var coordinates = new[]
        {
            pickupLatitude.Value, pickupLongitude.Value,
            dropoffLatitude.Value, dropoffLongitude.Value
        };
        if (coordinates.Any(value => !double.IsFinite(value)))
        {
            validationError = "Coordinates must be finite.";
            return false;
        }

        GeoPoint pickup;
        GeoPoint dropoff;
        try
        {
            pickup = new GeoPoint(pickupLatitude.Value, pickupLongitude.Value);
            dropoff = new GeoPoint(dropoffLatitude.Value, dropoffLongitude.Value);
        }
        catch (Exception ex) when (ex is ArgumentOutOfRangeException or ArgumentException)
        {
            validationError = ex.Message;
            return false;
        }

        IReadOnlyList<GeoPoint> validatedStops;
        try
        {
            validatedStops = TripStops.Validate(stops, pickup, dropoff);
        }
        catch (ArgumentException ex)
        {
            validationError = ex.Message;
            return false;
        }

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var route = new StraightLineRouteMetricsProvider(DeterministicOptions)
            .GetAsync(pickup, dropoff, tier, stops: validatedStops)
            .GetAwaiter().GetResult().Metrics!;
        var policy = DeterministicOptions.CreatePolicy(surgeBps: 0);
        var pricing = PricingEngine.Calculate(policy, new PricingInputs(
            tier, route.DistanceMeters, route.DurationSeconds, now));

        var distanceKm = route.DistanceMeters / 1000.0;
        var etaMinutes = (int)Math.Ceiling(distanceKm / AssumedAverageSpeedKmPerHour * 60.0);
        if (etaMinutes < MinimumEtaMinutes) etaMinutes = MinimumEtaMinutes;

        quote = new RideQuote(
            Guid.NewGuid(),
            FareSnapshot.FromPricing(pricing, now) with
            {
                DistanceSource = route.Source,
                RouteHash = route.RouteHash,
            },
            distanceKm,
            etaMinutes,
            now.Add(Ttl),
            QuoteVersion)
        {
            ServiceTier = tier,
            PaymentMethod = payment,
            RouteHash = route.RouteHash,
            DistanceSource = route.Source,
            Stops = validatedStops,
        };
        return true;
    }

    private static readonly PricingOptions DeterministicOptions = CreateOptions();

    private static PricingOptions CreateOptions()
    {
        var options = new PricingOptions
        {
            AllowStraightLineFallback = true,
            Surge = new SurgeOptions { Enabled = false },
            Promos = [],
        };
        options.Validate();
        return options;
    }
}
