using Driver.Api;
using Driver.Infrastructure;

namespace Driver.Tests;

// B-W03-01 (boundary) + B-W03-06 (config) + B-W03-M01 (fixture contract).
public sealed class DriverBoundaryTests
{
    [Fact]
    public void DbOptions_OwnsDriverDbOnly()
    {
        var opt = new DriverDbOptions();
        Assert.Equal("driver_db", opt.Database);
        Assert.Equal("driver_app", opt.Username);
        Assert.DoesNotContain("matching_db", opt.ConnectionString);
        Assert.DoesNotContain("trip_db", opt.ConnectionString);
    }

    [Fact]
    public void FixtureContract_HasRequiredShape()
    {
        var c = new DriverStateContract("d1", "AVAILABLE", 1, null, null);
        Assert.Equal("d1", c.DriverId);
        Assert.Equal("AVAILABLE", c.Status);
    }
}
