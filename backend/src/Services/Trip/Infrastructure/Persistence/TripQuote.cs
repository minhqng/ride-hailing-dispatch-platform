using Trip.Application;
using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// Durable quote lock for POST /quotes. The row carries the complete frozen
// price snapshot plus the route hash and commercial context. CreateRide
// redeems this exact price inside its TTL; a quote is no longer re-priced.
// Old advisory rows (pre quote-v2) have zero breakdown fields and are treated
// as legacy by QuoteLockPolicy.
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

    // Route/pricing snapshot (quote-v2).
    public double DistanceMeters { get; private set; }

    public double DurationSeconds { get; private set; }

    public string DistanceSource { get; private set; } = FareSnapshot.DistanceSourceLegacy;

    public string RouteHash { get; private set; } = string.Empty;

    // Ordered intermediate stops priced into this quote (jsonb). NULL on
    // legacy rows, which are only redeemable by a request without stops.
    public string? Stops { get; private set; }

    public long BaseMinor { get; private set; }

    public long DistanceMinor { get; private set; }

    public long TimeMinor { get; private set; }

    public long BookingMinor { get; private set; }

    public long TollMinor { get; private set; }

    public long ParkingMinor { get; private set; }

    public long WaitingMinor { get; private set; }

    public long SubtotalMinor { get; private set; }

    public long MinFareAdjustmentMinor { get; private set; }

    public long SurgeMinor { get; private set; }

    public int SurgeBps { get; private set; }

    public string? PromoCode { get; private set; }

    public long PromoDiscountMinor { get; private set; }

    public string MembershipTier { get; private set; } = FareSnapshot.MembershipTierBronze;

    public long MembershipDiscountMinor { get; private set; }

    public long TaxMinor { get; private set; }

    public string TaxMode { get; private set; } = FareSnapshot.TaxModeIncluded;

    public long CommissionMinor { get; private set; }

    public long DriverNetMinor { get; private set; }

    private TripQuote()
    {
    }

    internal static TripQuote Create(
        RideQuote quote, string riderId, GeoPoint pickup, GeoPoint dropoff,
        string serviceTier, string paymentMethod, DateTime createdAtUtc)
    {
        ArgumentNullException.ThrowIfNull(quote);
        var row = Create(
            quote.QuoteId,
            riderId,
            pickup.Latitude,
            pickup.Longitude,
            dropoff.Latitude,
            dropoff.Longitude,
            serviceTier,
            paymentMethod,
            quote.Fare,
            quote.RouteHash,
            quote.DistanceSource,
            createdAtUtc,
            quote.ExpiresAt,
            quote.Stops);
        row.EtaMinutes = quote.EtaMinutes;
        return row;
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
        FareSnapshot fare,
        string routeHash,
        string distanceSource,
        DateTime createdAtUtc,
        DateTime expiresAtUtc,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentNullException.ThrowIfNull(fare);
        ArgumentException.ThrowIfNullOrWhiteSpace(fare.Currency);
        ArgumentException.ThrowIfNullOrWhiteSpace(fare.PriceVersion);

        var row = new TripQuote
        {
            QuoteId = quoteId,
            RiderId = riderId,
            PickupLatitude = pickupLatitude,
            PickupLongitude = pickupLongitude,
            DropoffLatitude = dropoffLatitude,
            DropoffLongitude = dropoffLongitude,
            ServiceTier = serviceTier,
            PaymentMethod = paymentMethod,
            FareAmountMinor = fare.AmountMinor,
            FareCurrency = fare.Currency,
            FarePriceVersion = fare.PriceVersion,
            DistanceKm = fare.DistanceMeters / 1000.0,
            EtaMinutes = 0,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            ExpiresAt = DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc),
            DistanceMeters = fare.DistanceMeters,
            DurationSeconds = fare.DurationSeconds,
            DistanceSource = string.IsNullOrWhiteSpace(distanceSource)
                ? fare.DistanceSource
                : distanceSource,
            RouteHash = routeHash,
            Stops = RideStopsJson.Serialize(stops),
            BaseMinor = fare.BaseMinor,
            DistanceMinor = fare.DistanceMinor,
            TimeMinor = fare.TimeMinor,
            BookingMinor = fare.BookingMinor,
            TollMinor = fare.TollMinor,
            ParkingMinor = fare.ParkingMinor,
            WaitingMinor = fare.WaitingMinor,
            SubtotalMinor = fare.SubtotalMinor,
            MinFareAdjustmentMinor = fare.MinFareAdjustmentMinor,
            SurgeMinor = fare.SurgeMinor,
            SurgeBps = fare.SurgeBps,
            PromoCode = fare.PromoCode,
            PromoDiscountMinor = fare.PromoDiscountMinor,
            MembershipTier = fare.MembershipTier,
            MembershipDiscountMinor = fare.MembershipDiscountMinor,
            TaxMinor = fare.TaxMinor,
            TaxMode = fare.TaxMode,
            CommissionMinor = fare.CommissionMinor,
            DriverNetMinor = fare.DriverNetMinor,
        };

        return row;
    }

    // Compatibility overload for old tests/tools that construct a bare
    // advisory row. Production quote creation uses the FareSnapshot overload.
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
        var row = Create(
            quoteId, riderId,
            pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude,
            serviceTier, paymentMethod,
            new FareSnapshot(fareAmountMinor, fareCurrency, farePriceVersion, createdAtUtc),
            routeHash: string.Empty,
            distanceSource: FareSnapshot.DistanceSourceLegacy,
            createdAtUtc, expiresAtUtc);
        row.DistanceKm = distanceKm;
        row.EtaMinutes = etaMinutes;
        return row;
    }

    public FareSnapshot ToFareSnapshot()
    {
        var snapshot = new FareSnapshot(
            FareAmountMinor, FareCurrency, FarePriceVersion, CreatedAt)
        {
            DistanceMeters = DistanceMeters,
            DurationSeconds = DurationSeconds,
            DistanceSource = DistanceSource,
            RouteHash = RouteHash,
            BaseMinor = BaseMinor,
            DistanceMinor = DistanceMinor,
            TimeMinor = TimeMinor,
            BookingMinor = BookingMinor,
            TollMinor = TollMinor,
            ParkingMinor = ParkingMinor,
            WaitingMinor = WaitingMinor,
            SubtotalMinor = SubtotalMinor,
            MinFareAdjustmentMinor = MinFareAdjustmentMinor,
            SurgeMinor = SurgeMinor,
            SurgeBps = SurgeBps,
            PromoCode = PromoCode,
            PromoDiscountMinor = PromoDiscountMinor,
            MembershipTier = MembershipTier,
            MembershipDiscountMinor = MembershipDiscountMinor,
            TaxMinor = TaxMinor,
            TaxMode = TaxMode,
            CommissionMinor = CommissionMinor,
            DriverNetMinor = DriverNetMinor,
        };
        snapshot.ValidateBreakdown();
        return snapshot;
    }

    public IReadOnlyList<GeoPoint> ResolveStops() => RideStopsJson.Deserialize(Stops);

    public bool HasLockedBreakdown => SubtotalMinor > 0 || BaseMinor > 0;
}
