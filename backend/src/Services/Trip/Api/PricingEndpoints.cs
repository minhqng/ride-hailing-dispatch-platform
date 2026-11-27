using Trip.Application;

namespace Trip.Api;

// Read-only Rider pricing summary. The deployment-owned versioned table is the
// single source of every number, so Rider Home can render real "from" prices
// without a destination, quote lock or persisted state. There is no client
// input and no price calculation here.
public static class PricingEndpoints
{
    public static void MapPricingEndpoints(this WebApplication app)
    {
        app.MapGet("/pricing/tiers", HandleTiers).RequireAuthorization("Rider");
    }

    public sealed record PricingTierDto(
        string ServiceTier,
        long MinimumFareMinor,
        long BaseFareMinor,
        long PerKilometerMinor,
        long PerMinuteMinor);

    public sealed record PricingTiersDto(
        string TableVersion,
        string Currency,
        string Region,
        IReadOnlyList<PricingTierDto> Tiers);

    private static IResult HandleTiers(HttpContext http, PricingOptions options)
    {
        try
        {
            var table = options.ResolveTable();
            var tiers = table.Tiers.Values
                .OrderBy(tier => tier.MinimumFareMinor)
                .ThenBy(tier => tier.ServiceTier, StringComparer.Ordinal)
                .Select(tier => new PricingTierDto(
                    tier.ServiceTier,
                    tier.MinimumFareMinor,
                    tier.BaseMinor,
                    tier.PerKilometerMinor,
                    tier.PerMinuteMinor))
                .ToList();
            return Results.Ok(new PricingTiersDto(
                table.Version, table.Currency, table.Region, tiers));
        }
        catch (InvalidOperationException)
        {
            // A missing/mismatched table is a deployment fault: fail closed
            // with the stable envelope instead of inventing prices.
            return Results.Json(new ErrorEnvelope(
                ErrorCodes.InfrastructureError,
                "Pricing is temporarily unavailable.",
                RetryDirectives.RetrySameCommand,
                null,
                http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable);
        }
    }
}
