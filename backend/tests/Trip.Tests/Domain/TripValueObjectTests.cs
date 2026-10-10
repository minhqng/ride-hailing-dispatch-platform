using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Pure value-object tests: GeoPoint boundaries and FareSnapshot invariants.
public sealed class TripValueObjectTests
{
    [Theory]
    [InlineData(10.772, 106.698)]
    [InlineData(-90, -180)]
    [InlineData(90, 180)]
    [InlineData(0, 0)]
    public void GeoPoint_AcceptsValidCoordinates(double latitude, double longitude)
    {
        var point = new GeoPoint(latitude, longitude);

        Assert.Equal(latitude, point.Latitude);
        Assert.Equal(longitude, point.Longitude);
    }

    [Theory]
    [InlineData(90.0001, 0)]
    [InlineData(-90.0001, 0)]
    [InlineData(0, 180.0001)]
    [InlineData(0, -180.0001)]
    public void GeoPoint_RejectsOutOfRange(double latitude, double longitude)
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new GeoPoint(latitude, longitude));
    }

    [Fact]
    public void GeoPoint_RejectsNaN()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new GeoPoint(double.NaN, 0));
        Assert.Throws<ArgumentOutOfRangeException>(() => new GeoPoint(0, double.NaN));
    }

    [Fact]
    public void GeoPoint_RejectsInfinity()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new GeoPoint(double.PositiveInfinity, 0));
        Assert.Throws<ArgumentOutOfRangeException>(() => new GeoPoint(0, double.NegativeInfinity));
    }

    [Fact]
    public void FareSnapshot_CreatesValidFrozenSnapshot()
    {
        var frozenAt = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

        var fare = new FareSnapshot(185000, "VND", "v1", frozenAt);

        Assert.Equal(185000, fare.AmountMinor);
        Assert.Equal("VND", fare.Currency);
        Assert.Equal("v1", fare.PriceVersion);
        Assert.Equal(frozenAt, fare.FrozenAt);
        Assert.Equal(DateTimeKind.Utc, fare.FrozenAt.Kind);
    }

    [Fact]
    public void FareSnapshot_RejectsNegativeAmount()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            new FareSnapshot(-1, "VND", "v1", DateTime.UtcNow));
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    public void FareSnapshot_RejectsEmptyCurrency(string currency)
    {
        Assert.ThrowsAny<ArgumentException>(() =>
            new FareSnapshot(1000, currency, "v1", DateTime.UtcNow));
    }

    [Fact]
    public void FareSnapshot_HasValueEquality()
    {
        var frozenAt = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

        Assert.Equal(
            new FareSnapshot(185000, "VND", "v1", frozenAt),
            new FareSnapshot(185000, "VND", "v1", frozenAt));
    }
}
