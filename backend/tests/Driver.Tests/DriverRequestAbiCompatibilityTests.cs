using Driver.Application;
using Driver.Messaging;

namespace Driver.Tests;

public sealed class DriverRequestAbiCompatibilityTests
{
    [Fact]
    public void OriginalConstructorsAndExactFourOutputDeconstructSignaturesRemainAvailable()
    {
        var reserveTypes = new[] { typeof(string), typeof(Guid), typeof(Guid), typeof(int) };
        var releaseTypes = new[] { typeof(string), typeof(Guid), typeof(Guid), typeof(string) };
        var reserve = typeof(ReserveDriverRequest).GetConstructor(reserveTypes);
        var release = typeof(ReleaseDriverRequest).GetConstructor(releaseTypes);
        Assert.NotNull(reserve); Assert.NotNull(release);
        var reason = release.GetParameters()[3];
        Assert.True(reason.IsOptional); Assert.True(reason.HasDefaultValue); Assert.Null(reason.DefaultValue);
        Assert.NotNull(typeof(ReserveDriverRequest).GetMethod("Deconstruct", reserveTypes.Select(t => t.MakeByRefType()).ToArray()));
        Assert.NotNull(typeof(ReleaseDriverRequest).GetMethod("Deconstruct", releaseTypes.Select(t => t.MakeByRefType()).ToArray()));
        var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        Assert.Equal(new ReserveDriverRequest("driver", trip, reservation, 7), reserve.Invoke(["driver", trip, reservation, 7]));
        Assert.Equal(new ReleaseDriverRequest("driver", trip, reservation, null), release.Invoke(["driver", trip, reservation, null]));
    }

    [Fact]
    public void LegacySourceConstructionAndFourOutputDeconstructionExecute()
    {
        var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        var reserve = new ReserveDriverRequest("driver", trip, reservation, 7);
        var (driver, actualTrip, actualReservation, version) = reserve;
        Assert.Equal(("driver", trip, reservation, 7), (driver, actualTrip, actualReservation, version));
        var release = new ReleaseDriverRequest("driver", trip, reservation);
        var (releaseDriver, releaseTrip, releaseReservation, reason) = release;
        Assert.Equal(("driver", trip, reservation, (string?)null), (releaseDriver, releaseTrip, releaseReservation, reason));
        Assert.Null(reserve.Lineage); Assert.Null(release.Lineage);
    }

    [Fact]
    public void FiveArgumentAndInitOnlyLineageRetainRecordValueAndCloneSemantics()
    {
        var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        var lineage = new DriverEventLineage(4, "original-flow", "reserve-command");
        var reserve = new ReserveDriverRequest("driver", trip, reservation, 7, lineage);
        Assert.Equal(reserve, new ReserveDriverRequest("driver", trip, reservation, 7) { Lineage = lineage });
        var changed = reserve with { Lineage = new(9, "other-flow", "other-command") };
        Assert.NotEqual(reserve, changed); Assert.Equal(lineage, reserve.Lineage);
        Assert.Equal((reserve.DriverId, reserve.TripId, reserve.ReservationId, reserve.ExpectedVersion),
            (changed.DriverId, changed.TripId, changed.ReservationId, changed.ExpectedVersion));
        var release = new ReleaseDriverRequest("driver", trip, reservation, "cancelled", lineage);
        Assert.Equal(release, new ReleaseDriverRequest("driver", trip, reservation, "cancelled") { Lineage = lineage });
        Assert.Equal(release, release with { });
    }
}
