using Driver.Application;
using Driver.Domain;

namespace Driver.Tests;

// Pure/domain suite for the W6 reservation primitive (B-W06-01…B-W06-03).
// No database, no I/O: validation shape, fenced aggregate behavior, exact
// single-increment accounting, and replay-before-version precedence logic.
public sealed class ReserveDriverDomainTests
{
    [Theory]
    [InlineData("", 0)]
    [InlineData("   ", 0)]
    public async Task Validation_BlankDriverId_FailsBeforeSideEffect(string driverId, int version)
    {
        var svc = DriverBuilders.Service(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<Infrastructure.Persistence.DriverDbContext>().Options);
        var outcome = await svc.ReserveAsync(
            DriverBuilders.Reserve(driverId, Guid.NewGuid(), Guid.NewGuid(), version));
        var failure = Assert.IsType<ReserveDriverOutcome.ValidationFailure>(outcome);
        Assert.Contains("driverId", failure.Reason);
    }

    [Fact]
    public async Task Validation_EmptyTripOrReservationOrNegativeVersion_Fails()
    {
        var svc = DriverBuilders.Service(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<Infrastructure.Persistence.DriverDbContext>().Options);

        var emptyTrip = await svc.ReserveAsync(DriverBuilders.Reserve("d1", Guid.Empty, Guid.NewGuid(), 0));
        Assert.IsType<ReserveDriverOutcome.ValidationFailure>(emptyTrip);

        var emptyReservation = await svc.ReserveAsync(DriverBuilders.Reserve("d1", Guid.NewGuid(), Guid.Empty, 0));
        Assert.IsType<ReserveDriverOutcome.ValidationFailure>(emptyReservation);

        var negativeVersion = await svc.ReserveAsync(DriverBuilders.Reserve("d1", Guid.NewGuid(), Guid.NewGuid(), -1));
        Assert.IsType<ReserveDriverOutcome.ValidationFailure>(negativeVersion);
    }

    [Fact]
    public void FencedAggregate_AvailableWithIdentities_ReservesAndIncrementsExactlyOnce()
    {
        var aggregate = new DriverAggregate("d1", DriverStatus.Available, 7);
        Assert.True(aggregate.TryReserve(Guid.NewGuid(), Guid.NewGuid()));
        Assert.Equal(DriverStatus.Reserved, aggregate.Status);
        Assert.Equal(8, aggregate.Version);
        Assert.NotNull(aggregate.ReservationId);
        Assert.NotNull(aggregate.ReservedTripId);
    }

    [Fact]
    public void FencedAggregate_RejectsEmptyIdentitiesWithoutMutation()
    {
        var aggregate = new DriverAggregate("d1", DriverStatus.Available, 7);
        Assert.False(aggregate.TryReserve(Guid.Empty, Guid.NewGuid()));
        Assert.False(aggregate.TryReserve(Guid.NewGuid(), Guid.Empty));
        Assert.Equal(DriverStatus.Available, aggregate.Status);
        Assert.Equal(7, aggregate.Version);
        Assert.Null(aggregate.ReservationId);
        Assert.Null(aggregate.ReservedTripId);
    }

    [Fact]
    public void FencedAggregate_RejectsNonAvailableWithoutMutation()
    {
        foreach (var status in new[] { DriverStatus.Offline, DriverStatus.Reserved, DriverStatus.OnTrip })
        {
            var aggregate = new DriverAggregate("d1", status, 4);
            Assert.False(aggregate.TryReserve(Guid.NewGuid(), Guid.NewGuid()));
            Assert.Equal(status, aggregate.Status);
            Assert.Equal(4, aggregate.Version);
        }
    }

    [Fact]
    public void FencedAggregate_SecondReserveWithoutRelease_Fails()
    {
        var aggregate = new DriverAggregate("d1", DriverStatus.Available, 0);
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        Assert.True(aggregate.TryReserve(r, t));
        Assert.False(aggregate.TryReserve(Guid.NewGuid(), Guid.NewGuid()));
        Assert.Equal(1, aggregate.Version);
        Assert.Equal(r, aggregate.ReservationId);
        Assert.Equal(t, aggregate.ReservedTripId);
    }

    [Fact]
    public void StructuralAggregate_UnchangedByW6Extension()
    {
        // The W4 structural guard keeps its exact behavior: AVAILABLE →
        // RESERVED with a single increment and no identity.
        var aggregate = new DriverAggregate("d1", DriverStatus.Available, 0);
        Assert.True(aggregate.TryReserve());
        Assert.Equal(DriverStatus.Reserved, aggregate.Status);
        Assert.Equal(1, aggregate.Version);
        Assert.Null(aggregate.ReservationId);
    }

    [Fact]
    public void OutcomeModel_ReplayCarriesIdentityAndVersion()
    {
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        var projection = new ReservationProjectionOutcome(
            ReservationProjectionResult.Deferred, "deferred:no-authoritative-location-in-w6");
        var replay = new ReserveDriverOutcome.ReplaySuccess("d1", t, r, 8, projection);
        Assert.Equal("d1", replay.DriverId);
        Assert.Equal(t, replay.TripId);
        Assert.Equal(r, replay.ReservationId);
        Assert.Equal(8, replay.Version);
        Assert.Equal(ReservationProjectionResult.Deferred, replay.Projection.Result);
    }
}
