using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Domain.Pricing;

namespace Trip.Application;

public enum PricingStatus
{
    Priced,
    RouteUnavailable,
    PromoRejected,
    ValidationFailure,
}

public sealed record PricingOutcome(
    PricingStatus Status,
    PricingResult? Pricing,
    RouteMetrics? Route,
    string? ErrorCode,
    string? Message)
{
    public static PricingOutcome Ok(PricingResult pricing, RouteMetrics route) =>
        new(PricingStatus.Priced, pricing, route, null, null);

    public static PricingOutcome RouteUnavailable() => new(
        PricingStatus.RouteUnavailable, null, null,
        RouteMetricsResult.RouteUnavailable,
        "A route could not be calculated; retry the request.");

    public static PricingOutcome PromoInvalid(string message) => new(
        PricingStatus.PromoRejected, null, null, PromoCatalog.PromoInvalid, message);

    public static PricingOutcome Invalid(string message) => new(
        PricingStatus.ValidationFailure, null, null, "VALIDATION_FAILED", message);
}

// Application service joining deployment config, the server-owned promo
// catalog, route metrics and the pure engine. It is the ONLY production
// pricing entrypoint; clients cannot supply a multiplier, amount or discount.
public sealed class TripPricingService
{
    private readonly PricingOptions _options;
    private readonly IRouteMetricsProvider _routes;
    private readonly PromoCatalog _promos;
    private readonly SurgeSchedule _surge;

    public TripPricingService(PricingOptions options, IRouteMetricsProvider routes)
    {
        ArgumentNullException.ThrowIfNull(options);
        ArgumentNullException.ThrowIfNull(routes);
        options.Validate();
        _options = options;
        _routes = routes;
        _promos = new PromoCatalog(options);
        _surge = options.CreateSurgeSchedule();
    }

    public string PriceVersion => _options.TableVersion;

    public async Task<RouteMetricsResult> GetRouteAsync(
        GeoPoint pickup, GeoPoint dropoff, string serviceTier,
        CancellationToken cancellationToken = default,
        IReadOnlyList<GeoPoint>? stops = null) =>
        await _routes.GetAsync(pickup, dropoff, serviceTier, cancellationToken, stops)
            .ConfigureAwait(false);

    public async Task<PricingOutcome> PriceAsync(
        GeoPoint pickup,
        GeoPoint dropoff,
        DateTime nowUtc,
        string serviceTier,
        string? promoCode,
        long tollMinor = 0,
        long parkingMinor = 0,
        int waitingMinutes = 0,
        CancellationToken cancellationToken = default,
        MembershipBenefit? membership = null,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        if (!TripServiceTier.TryNormalize(serviceTier, out var normalizedTier))
            return PricingOutcome.Invalid("Unknown service tier.");

        if (!_promos.TryResolve(promoCode, now, out var promo, out var promoError))
            return PricingOutcome.PromoInvalid(promoError ?? "The promo code is not valid.");

        var routeResult = await _routes.GetAsync(
                pickup, dropoff, normalizedTier, cancellationToken, stops)
            .ConfigureAwait(false);
        if (routeResult.Metrics is null)
            return PricingOutcome.RouteUnavailable();

        try
        {
            var policy = _options.CreatePolicy(_surge.ResolveBps(now));
            var benefit = membership ?? MembershipBenefit.Bronze;
            var pricing = PricingEngine.Calculate(policy, new PricingInputs(
                normalizedTier,
                routeResult.Metrics.DistanceMeters,
                routeResult.Metrics.DurationSeconds,
                now,
                tollMinor,
                parkingMinor,
                waitingMinutes,
                promo,
                benefit.Tier,
                benefit.DiscountBps,
                benefit.MaxDiscountMinor));

            if (promo is not null && !pricing.PromoApplied)
            {
                return PricingOutcome.PromoInvalid(
                    "The promo does not meet this ride's minimum fare.");
            }

            return PricingOutcome.Ok(pricing, routeResult.Metrics);
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException or OverflowException)
        {
            return PricingOutcome.Invalid(ex.Message);
        }
    }

    // Deterministic test/development helper: straight-line metrics, surge off.
    // Production never constructs this overload.
    public static TripPricingService CreateDeterministic()
    {
        var options = new PricingOptions
        {
            AllowStraightLineFallback = true,
            Surge = new SurgeOptions { Enabled = false },
            Promos = [],
        };
        options.Validate();
        return new TripPricingService(options, new StraightLineRouteMetricsProvider(options));
    }
}
