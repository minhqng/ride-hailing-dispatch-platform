namespace Trip.Domain.Pricing;

// Server-owned promotion definition. The client may only send the code; all
// amounts, caps and validity windows live in deployment configuration.
// Codes are compared case-insensitively and a ride may apply at most one.
public sealed record PromoDefinition(
    string Code,
    int Percent,
    long FixedMinor,
    long MaxDiscountMinor,
    long MinSubtotalMinor,
    DateTime ValidFromUtc,
    DateTime ValidToUtc,
    bool Active = true)
{
    public void Validate()
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(Code);
        if (Code.Length > 32) throw new ArgumentException("Promo code must be at most 32 characters.");
        if (Percent is < 0 or > 100) throw new ArgumentOutOfRangeException(nameof(Percent));
        if (FixedMinor < 0 || MaxDiscountMinor < 0 || MinSubtotalMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(FixedMinor));
        if (Percent == 0 && FixedMinor == 0 && Active)
            throw new ArgumentException("A promo must define a percent or fixed discount.");
        if (ValidToUtc <= ValidFromUtc)
            throw new ArgumentException("Promo validity window must be positive.");
    }

    public bool IsActiveAt(DateTime nowUtc) =>
        Active && nowUtc >= ValidFromUtc && nowUtc < ValidToUtc;

    // Percent promos and fixed promos are mutually exclusive: percent wins
    // when configured, otherwise the fixed amount. The cap is always applied.
    public long DiscountFor(long eligibleMinor)
    {
        if (eligibleMinor <= 0) return 0;

        decimal raw = Percent > 0
            ? eligibleMinor * Percent / 100m
            : FixedMinor;

        var discount = (long)decimal.Round(raw, 0, MidpointRounding.AwayFromZero);
        if (MaxDiscountMinor > 0 && discount > MaxDiscountMinor)
            discount = MaxDiscountMinor;
        if (discount > eligibleMinor) discount = eligibleMinor;
        return discount < 0 ? 0 : discount;
    }
}
