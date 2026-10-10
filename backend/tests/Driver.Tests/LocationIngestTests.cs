using Driver.Domain;

namespace Driver.Tests;

// B-W04-03/04: structural validation + messageId dedup. No status mutation here.
public sealed class LocationIngestTests
{
    private static LocationSample Valid() => new("m1", "s1", 1, DateTime.UtcNow, 10.76, 106.68, 5);

    [Fact]
    public void ValidSample_Accepted()
    {
        Assert.True(LocationValidator.IsValid(Valid()));
    }

    [Theory]
    [InlineData(-91)]
    [InlineData(91)]
    public void InvalidLat_Rejected(double lat)
    {
        var s = Valid() with { Lat = lat };
        Assert.False(LocationValidator.IsValid(s));
    }

    [Theory]
    [InlineData(-181)]
    [InlineData(181)]
    public void InvalidLon_Rejected(double lon)
    {
        var s = Valid() with { Lon = lon };
        Assert.False(LocationValidator.IsValid(s));
    }

    [Fact]
    public void NanOrMissingFields_Rejected()
    {
        Assert.False(LocationValidator.IsValid(Valid() with { Lat = double.NaN }));
        Assert.False(LocationValidator.IsValid(Valid() with { Lon = double.PositiveInfinity }));
        Assert.False(LocationValidator.IsValid(Valid() with { MessageId = "" }));
        Assert.False(LocationValidator.IsValid(Valid() with { DeviceSessionId = "" }));
    }

    [Fact]
    public void DuplicateMessageId_SafeNoOp()
    {
        var dedup = new LocationDedup();
        Assert.True(dedup.TryAdd("m1"));
        Assert.False(dedup.TryAdd("m1"));
        Assert.True(dedup.TryAdd("m2"));
    }

    [Fact]
    public void ConcurrentDuplicateMessageId_ExactlyOneWinner()
    {
        // Process-local optimization may be shared across handlers: exactly
        // one caller wins per messageId, with no lost or duplicated wins.
        var dedup = new LocationDedup();
        var wins = 0;
        Parallel.For(0, 64, _ =>
        {
            if (dedup.TryAdd("m-shared"))
                Interlocked.Increment(ref wins);
        });
        Assert.Equal(1, wins);
        Assert.False(dedup.TryAdd("m-shared"));
    }
}
