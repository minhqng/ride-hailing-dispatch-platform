using Trip.Domain.Pricing;

namespace Trip.Application;

// Server-owned promo lookup. Codes are case-insensitive and normalized to
// upper case; an unknown, inactive or out-of-window code is rejected rather
// than silently ignored.
public sealed class PromoCatalog
{
    public const string PromoInvalid = "PROMO_INVALID";

    private readonly Dictionary<string, PromoDefinition> _promos;

    public PromoCatalog(PricingOptions options)
    {
        _promos = options.Promos
            .Select(p => p.ToDefinition())
            .ToDictionary(p => p.Code, StringComparer.OrdinalIgnoreCase);
    }

    public bool TryResolve(
        string? rawCode, DateTime nowUtc,
        out PromoDefinition? promo, out string? error)
    {
        promo = null;
        error = null;
        if (string.IsNullOrWhiteSpace(rawCode)) return true;

        var code = rawCode.Trim();
        if (code.Length > 32)
        {
            error = "Promo code must be at most 32 characters.";
            return false;
        }

        if (!_promos.TryGetValue(code, out var definition))
        {
            error = "The promo code is not valid.";
            return false;
        }

        if (!definition.IsActiveAt(DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc)))
        {
            error = "The promo code is not active at this time.";
            return false;
        }

        promo = definition;
        return true;
    }
}
