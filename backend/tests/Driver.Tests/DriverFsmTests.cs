using Driver.Domain;

namespace Driver.Tests;

// B-W04-01: legal/illegal transitions + version increments. Pure domain, no DB/OCC.
public sealed class DriverFsmTests
{
    [Fact]
    public void GoOnline_RequiresOfflineAndFreshLocation()
    {
        var d = new DriverAggregate("d1", DriverStatus.Offline, 0);
        Assert.False(d.TryGoOnline(false));
        Assert.Equal(DriverStatus.Offline, d.Status);
        Assert.True(d.TryGoOnline(true));
        Assert.Equal(DriverStatus.Available, d.Status);
        Assert.Equal(1, d.Version);
    }

    [Fact]
    public void GoOffline_OnlyFromAvailable()
    {
        var d = new DriverAggregate("d1", DriverStatus.Available, 3);
        Assert.True(d.TryGoOffline());
        Assert.Equal(DriverStatus.Offline, d.Status);
        Assert.Equal(4, d.Version);

        var reserved = new DriverAggregate("d1", DriverStatus.Reserved, 3);
        Assert.False(reserved.TryGoOffline());
    }

    [Fact]
    public void Reserve_Release_OnTrip_Complete_LegalPath()
    {
        var d = new DriverAggregate("d1", DriverStatus.Available, 0);
        Assert.True(d.TryReserve());
        Assert.True(d.TryMarkOnTrip());
        Assert.True(d.TryCompleteTrip());
        Assert.Equal(DriverStatus.Available, d.Status);
        Assert.Equal(3, d.Version);
    }

    [Fact]
    public void IllegalTransitions_Rejected()
    {
        Assert.False(new DriverAggregate("d1", DriverStatus.Offline, 0).TryReserve());
        Assert.False(new DriverAggregate("d1", DriverStatus.Offline, 0).TryMarkOnTrip());
        Assert.False(new DriverAggregate("d1", DriverStatus.Available, 0).TryMarkOnTrip());
        Assert.False(new DriverAggregate("d1", DriverStatus.Available, 0).TryCompleteTrip());
        Assert.False(new DriverAggregate("d1", DriverStatus.Reserved, 0).TryGoOnline(true));
    }
}
