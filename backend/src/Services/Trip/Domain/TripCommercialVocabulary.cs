namespace Trip.Domain;

// Rider-selected commercial choices persisted on the Trip (product parity).
// These are closed P0 vocabularies: unknown values fail validation instead of
// silently falling back, so a client cannot invent a pricing tier or payment
// method the server later misrepresents in a receipt.
public static class TripServiceTier
{
    public const string Motorbike = "MOTORBIKE";
    public const string Car = "CAR";
    public const string LargeCar = "LARGE_CAR";

    // Legacy/default clients omit the field; MOTORBIKE preserves the original
    // P0 fare and keeps their idempotency fingerprint unchanged.
    public const string Default = Motorbike;

    public static bool TryNormalize(string? value, out string normalized)
    {
        normalized = Default;
        if (string.IsNullOrWhiteSpace(value))
        {
            return true;
        }

        var candidate = value.Trim().ToUpperInvariant();
        if (candidate is Motorbike or Car or LargeCar)
        {
            normalized = candidate;
            return true;
        }

        return false;
    }
}

public static class TripPaymentMethod
{
    public const string Cash = "CASH";
    public const string Card = "CARD";
    public const string Wallet = "WALLET";

    public const string Default = Cash;

    public static bool TryNormalize(string? value, out string normalized)
    {
        normalized = Default;
        if (string.IsNullOrWhiteSpace(value))
        {
            return true;
        }

        var candidate = value.Trim().ToUpperInvariant();
        if (candidate is Cash or Card or Wallet)
        {
            normalized = candidate;
            return true;
        }

        return false;
    }
}
