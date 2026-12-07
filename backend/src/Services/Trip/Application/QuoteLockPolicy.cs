using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// Redemption guard for a locked quote. CreateRide never re-prices a valid
// quote: it validates the persisted snapshot and freezes those exact amounts.
// Any mismatch is QUOTE_INVALID; an expired quote is QUOTE_EXPIRED. Legacy
// advisory rows without a locked breakdown cannot be redeemed.
public static class QuoteLockPolicy
{
    public const string QuoteInvalid = "QUOTE_INVALID";
    public const string QuoteExpired = "QUOTE_EXPIRED";
    private const double CoordinateTolerance = 1e-9;

    public static bool TryValidate(
        TripQuote? quote,
        string riderId,
        GeoPoint pickup,
        GeoPoint dropoff,
        string serviceTier,
        string paymentMethod,
        string? promoCode,
        RouteMetrics currentRoute,
        DateTime nowUtc,
        string expectedPriceVersion,
        out string code,
        out string message,
        IReadOnlyList<GeoPoint>? stops = null)
    {
        code = string.Empty;
        message = string.Empty;

        if (quote is null)
        {
            code = QuoteInvalid;
            message = "The quote does not exist for the Rider.";
            return false;
        }

        if (!string.Equals(quote.RiderId, riderId, StringComparison.Ordinal))
        {
            code = QuoteInvalid;
            message = "The quote does not exist for the Rider.";
            return false;
        }

        if (DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc) >= quote.ExpiresAt)
        {
            code = QuoteExpired;
            message = "The quote has expired; request a fresh quote.";
            return false;
        }

        IReadOnlyList<GeoPoint> quotedStops;
        try
        {
            quotedStops = quote.ResolveStops();
        }
        catch (ArgumentException)
        {
            code = QuoteInvalid;
            message = "The quoted stops are not consistent; request a fresh quote.";
            return false;
        }

        if (Math.Abs(quote.PickupLatitude - pickup.Latitude) > CoordinateTolerance ||
            Math.Abs(quote.PickupLongitude - pickup.Longitude) > CoordinateTolerance ||
            Math.Abs(quote.DropoffLatitude - dropoff.Latitude) > CoordinateTolerance ||
            Math.Abs(quote.DropoffLongitude - dropoff.Longitude) > CoordinateTolerance ||
            !TripStops.SequenceEqual(quotedStops, stops) ||
            !string.Equals(quote.ServiceTier, serviceTier, StringComparison.Ordinal) ||
            !string.Equals(quote.PaymentMethod, paymentMethod, StringComparison.Ordinal) ||
            !string.Equals(NormalizePromo(quote.PromoCode), NormalizePromo(promoCode),
                StringComparison.Ordinal))
        {
            code = QuoteInvalid;
            message = "The quote does not match this ride request.";
            return false;
        }

        if (!quote.HasLockedBreakdown ||
            !string.Equals(quote.FarePriceVersion, expectedPriceVersion, StringComparison.Ordinal) ||
            !string.Equals(quote.RouteHash, currentRoute.RouteHash, StringComparison.Ordinal) ||
            !string.Equals(quote.DistanceSource, currentRoute.Source, StringComparison.Ordinal))
        {
            code = QuoteInvalid;
            message = "The quoted price or route is no longer valid; request a fresh quote.";
            return false;
        }

        var expectedTotal = checked(
            quote.BaseMinor + quote.DistanceMinor + quote.TimeMinor + quote.BookingMinor +
            quote.TollMinor + quote.ParkingMinor + quote.WaitingMinor +
            quote.MinFareAdjustmentMinor + quote.SurgeMinor - quote.PromoDiscountMinor -
            quote.MembershipDiscountMinor +
            (string.Equals(quote.TaxMode, FareSnapshot.TaxModeExcluded, StringComparison.Ordinal)
                ? quote.TaxMinor
                : 0));

        if (quote.FareAmountMinor != expectedTotal ||
            quote.PromoDiscountMinor < 0 ||
            quote.MembershipDiscountMinor < 0 ||
            !global::Trip.Domain.Membership.MembershipTier.TryNormalize(
                quote.MembershipTier, out _) ||
            quote.FareAmountMinor < 0)
        {
            code = QuoteInvalid;
            message = "The quoted amount is not consistent; request a fresh quote.";
            return false;
        }

        return true;
    }

    private static string NormalizePromo(string? code) =>
        string.IsNullOrWhiteSpace(code) ? string.Empty : code.Trim().ToUpperInvariant();
}
