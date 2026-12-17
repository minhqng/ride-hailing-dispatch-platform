using Matching.Tests.Fixtures;

namespace Matching.Tests;

public sealed class SeedTests
{
    [Fact]
    public void Drivers_HasExpectedShape()
    {
        var drivers = DeterministicSeed.Drivers();
        Assert.Equal(3, drivers.Count);
        Assert.Equal("D1", drivers[0].DriverId);
        Assert.Equal("D2", drivers[1].DriverId);
        Assert.Equal("D3", drivers[2].DriverId);
    }

    [Fact]
    public void Seed_IsDeterministic()
    {
        var a = DeterministicSeed.Drivers();
        var b = DeterministicSeed.Drivers();
        Assert.Equal(a.Select(d => d.DriverId), b.Select(d => d.DriverId));
        Assert.Equal(a.Select(d => d.Lat), b.Select(d => d.Lat));
    }
}
