namespace Trip.Domain;

// Frozen fare attached to a Trip by Trip policy (docs/00 §2.2, §4.3; docs/01 §1.1).
//
// Canonical facts: the snapshot is owned/frozen by Trip policy, becomes the
// canonical fare basis for the Trip after freeze, never mutates afterwards,
// and Ride Rescue later preserves the same snapshot. P0 pricing is
// deterministic/simple with no surge.
//
// Representation is an IMPLEMENTATION DECISION (canonical docs freeze no final
// formula or currency system): integer minor units avoid float/double money
// error and map exactly to PostgreSQL bigint. The VND baseline follows the
// existing executable TripSnapshot fixtures, not a canonical currency freeze.
public sealed record FareSnapshot
{
    // Deterministic monetary amount in minor units (e.g. VND dong, no subunit).
    public long AmountMinor { get; init; }

    // Implementation baseline: "VND" per existing fixtures. Not canonical.
    public string Currency { get; init; }

    // Identity of the pricing/policy version that produced this snapshot.
    public string PriceVersion { get; init; }

    public DateTime FrozenAt { get; init; }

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
}
