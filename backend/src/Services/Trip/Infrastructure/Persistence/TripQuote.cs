namespace Trip.Infrastructure.Persistence;

// Durable redemption record for POST /quotes. The quote contract is still
// advisory: the row carries no reservation or price lock and is only consulted
// when CreateRide receives an optional quoteId. Expired/mismatched rows are
// rejected; a matching row is re-priced and frozen by CreateRide policy.
public sealed class TripQuote
{
    public Guid QuoteId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    public double PickupLatitude { get; private set; }

    public double PickupLongitude { get; private set; }

    public double DropoffLatitude { get; private set; }

    public double DropoffLongitude { get; private set; }

    public string ServiceTier { get; private set; } = "MOTORBIKE";

    public string PaymentMethod { get; private set; } = "CASH";

    public long FareAmountMinor { get; private set; }

    public string FareCurrency { get; private set; } = "VND";

    public string FarePriceVersion { get; private set; } = "p0-v1";

    public double DistanceKm { get; private set; }

    public int EtaMinutes { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime ExpiresAt { get; private set; }

    private TripQuote()
    {
    }

    internal static TripQuote Create(
        Guid quoteId,
        string riderId,
        double pickupLatitude,
        double pickupLongitude,
        double dropoffLatitude,
        double dropoffLongitude,
        string serviceTier,
        string paymentMethod,
        long fareAmountMinor,
        string fareCurrency,
        string farePriceVersion,
        double distanceKm,
        int etaMinutes,
        DateTime createdAtUtc,
        DateTime expiresAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(fareCurrency);
        ArgumentException.ThrowIfNullOrWhiteSpace(farePriceVersion);

        return new TripQuote
        {
            QuoteId = quoteId,
            RiderId = riderId,
            PickupLatitude = pickupLatitude,
            PickupLongitude = pickupLongitude,
            DropoffLatitude = dropoffLatitude,
            DropoffLongitude = dropoffLongitude,
            ServiceTier = serviceTier,
            PaymentMethod = paymentMethod,
            FareAmountMinor = fareAmountMinor,
            FareCurrency = fareCurrency,
            FarePriceVersion = farePriceVersion,
            DistanceKm = distanceKm,
            EtaMinutes = etaMinutes,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            ExpiresAt = DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc),
        };
    }
}
