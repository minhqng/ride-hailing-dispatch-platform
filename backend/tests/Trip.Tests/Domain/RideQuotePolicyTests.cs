using Trip.Application;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Pure unit proofs for the synchronous quote factory used by tests/tooling.
// Pins the shared p1-v1 fare policy, deterministic straight-line distance/ETA,
// expiry window and validation behavior. Production HTTP uses TripPricingService.
public sealed class RideQuotePolicyTests
{
    private static readonly DateTime Now =
        new(2026, 11, 27, 8, 0, 0, DateTimeKind.Utc);

    private static RideQuote CreateQuote(DateTime? now = null)
    {
        var created = RideQuotePolicy.TryCreate(
            10.772, 106.698, 10.818, 106.652,
            now ?? Now,
            out var quote,
            out var error);
        Assert.True(created, error);
        return quote;
    }

    [Fact]
    public void TryCreate_ValidPoints_ReturnsFullQuoteShape()
    {
        var quote = CreateQuote();

        Assert.NotEqual(Guid.Empty, quote.QuoteId);
        Assert.Equal(80861, quote.Fare.AmountMinor);
        Assert.Equal("VND", quote.Fare.Currency);
        Assert.Equal("p1-v1", quote.Fare.PriceVersion);
        Assert.Equal(Now, quote.Fare.FrozenAt);
        Assert.InRange(quote.DistanceKm, 7.1, 7.2);
        Assert.True(quote.EtaMinutes >= 1);
        Assert.Equal(Now.AddMinutes(5), quote.ExpiresAt);
        Assert.Equal("quote-v2", quote.QuoteVersion);
    }

    [Fact]
    public void TryCreate_SamePointsDifferentTime_HasSameFareAndEta()
    {
        var earlier = CreateQuote();
        var later = CreateQuote(Now.AddHours(3));

        Assert.Equal(earlier.Fare.AmountMinor, later.Fare.AmountMinor);
        Assert.Equal(earlier.Fare.Currency, later.Fare.Currency);
        Assert.Equal(earlier.Fare.PriceVersion, later.Fare.PriceVersion);
        Assert.Equal(earlier.DistanceKm, later.DistanceKm);
        Assert.Equal(earlier.EtaMinutes, later.EtaMinutes);
        Assert.Equal(earlier.QuoteVersion, later.QuoteVersion);
        // Quotes are not idempotent authority; a new call may mint a new id.
        Assert.Equal(TimeSpan.FromMinutes(5), later.ExpiresAt - later.Fare.FrozenAt);
    }

    [Fact]
    public void TryCreate_ZeroDistance_ReturnsBaseFareAndMinimumEta()
    {
        var created = RideQuotePolicy.TryCreate(
            10.0, 106.0, 10.0, 106.0, Now,
            out var quote,
            out var error);

        Assert.True(created, error);
        Assert.Equal(20_000, quote.Fare.AmountMinor);
        Assert.Equal(0, quote.DistanceKm);
        Assert.Equal(1, quote.EtaMinutes);
        Assert.Equal(6_000, quote.Fare.MinFareAdjustmentMinor);
    }

    [Theory]
    [InlineData(double.NaN, 106.698, 10.818, 106.652)]
    [InlineData(10.772, double.PositiveInfinity, 10.818, 106.652)]
    [InlineData(10.772, 106.698, double.NegativeInfinity, 106.652)]
    [InlineData(10.772, 106.698, 10.818, double.NaN)]
    public void TryCreate_NonFiniteCoordinate_IsRejected(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon)
    {
        var created = RideQuotePolicy.TryCreate(
            pickupLat, pickupLon, dropoffLat, dropoffLon, Now,
            out _,
            out var error);

        Assert.False(created);
        Assert.Equal("Coordinates must be finite.", error);
    }

    [Theory]
    [InlineData(91.0, 0.0, 10.0, 0.0)]
    [InlineData(-91.0, 0.0, 10.0, 0.0)]
    [InlineData(10.0, 181.0, 10.0, 0.0)]
    [InlineData(10.0, -181.0, 10.0, 0.0)]
    [InlineData(10.0, 0.0, 91.0, 0.0)]
    public void TryCreate_OutOfRangeCoordinate_IsRejected(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon)
    {
        var created = RideQuotePolicy.TryCreate(
            pickupLat, pickupLon, dropoffLat, dropoffLon, Now,
            out _,
            out var error);

        Assert.False(created);
        Assert.False(string.IsNullOrWhiteSpace(error));
    }

    [Fact]
    public void TryCreate_MissingCoordinate_IsRejected()
    {
        var created = RideQuotePolicy.TryCreate(
            10.772, null, 10.818, 106.652, Now,
            out _,
            out var error);

        Assert.False(created);
        Assert.Equal("Pickup and dropoff latitude/longitude are required.", error);
    }
}
