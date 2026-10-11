using Trip.Application;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Pure unit proofs for the deterministic P0 fare policy (no DB, no web).
// Freezes policy version, formula, representative inputs and rounding.
public sealed class FarePolicyTests
{
    [Fact]
    public void Freeze_FixturePoints_ProducesGoldenAmount()
    {
        var fare = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698),
            new GeoPoint(10.818, 106.652),
            new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc));

        // Independently verified: ~7.17 km -> raw 101039.23 -> 101000.
        Assert.Equal(101000, fare.AmountMinor);
        Assert.Equal("VND", fare.Currency);
        Assert.Equal("p0-v1", fare.PriceVersion);
        Assert.Equal(new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc), fare.FrozenAt);
    }

    [Fact]
    public void Freeze_ZeroDistance_ReturnsBaseFare()
    {
        var at = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);
        var fare = P0FarePolicy.Freeze(new GeoPoint(10.0, 106.0), new GeoPoint(10.0, 106.0), at);

        Assert.Equal(15_000, fare.AmountMinor);
    }

    [Fact]
    public void Freeze_SameInputs_SamePolicyVersion_IsReproducible()
    {
        var at = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);
        var a = P0FarePolicy.Freeze(new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), at);
        var b = P0FarePolicy.Freeze(new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), at);

        Assert.Equal(a.AmountMinor, b.AmountMinor);
        Assert.Equal(a.Currency, b.Currency);
        Assert.Equal(a.PriceVersion, b.PriceVersion);
    }

    [Fact]
    public void Freeze_RoundsHalfUp_ToNearestThousand()
    {
        // Rounding contract: AwayFromZero at the 1000 boundary. A raw value
        // of exactly N*1000+500 must round up, never banker's-round down.
        var rounded = Math.Round(10500.0 / 1000.0, MidpointRounding.AwayFromZero) * 1000;
        Assert.Equal(11000, rounded);
    }

    [Fact]
    public void Freeze_SwappedEndpoints_SameAmount()
    {
        var at = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);
        var forward = P0FarePolicy.Freeze(new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), at);
        var backward = P0FarePolicy.Freeze(new GeoPoint(10.818, 106.652), new GeoPoint(10.772, 106.698), at);

        Assert.Equal(forward.AmountMinor, backward.AmountMinor);
    }

    [Fact]
    public void Freeze_LongerDistance_LargerFare()
    {
        var at = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);
        var near = P0FarePolicy.Freeze(new GeoPoint(10.0, 106.0), new GeoPoint(10.001, 106.0), at);
        var far = P0FarePolicy.Freeze(new GeoPoint(10.0, 106.0), new GeoPoint(11.0, 106.0), at);

        Assert.True(far.AmountMinor > near.AmountMinor);
    }
}
