using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure.Persistence;

namespace Driver.Tests;

// Pure/domain suite for the W7 fenced release guard + release validation.
// No database, no I/O: TryReleaseExact fencing, single-increment
// accounting, and request validation shape.
public sealed class DriverReleaseDomainTests
{
    [Fact]
    public void ReleaseExact_MatchingIdentity_ClearsAndIncrementsOnce()
    {
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        var aggregate = new DriverAggregate("d1", DriverStatus.Reserved, 7, r, t);
        Assert.True(aggregate.TryReleaseExact(r, t));
        Assert.Equal(DriverStatus.Available, aggregate.Status);
        Assert.Equal(8, aggregate.Version);
        Assert.Null(aggregate.ReservationId);
        Assert.Null(aggregate.ReservedTripId);
    }

    [Fact]
    public void ReleaseExact_StaleReservation_NeverFreesCurrent()
    {
        var r1 = Guid.NewGuid();
        var t1 = Guid.NewGuid();
        var aggregate = new DriverAggregate("d1", DriverStatus.Reserved, 7, r1, t1);
        Assert.False(aggregate.TryReleaseExact(Guid.NewGuid(), t1));
        Assert.False(aggregate.TryReleaseExact(r1, Guid.NewGuid()));
        Assert.False(aggregate.TryReleaseExact(Guid.NewGuid(), Guid.NewGuid()));
        Assert.Equal(DriverStatus.Reserved, aggregate.Status);
        Assert.Equal(7, aggregate.Version);
        Assert.Equal(r1, aggregate.ReservationId);
        Assert.Equal(t1, aggregate.ReservedTripId);
    }

    [Fact]
    public void ReleaseExact_EmptyIdentities_RejectedWithoutMutation()
    {
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        var aggregate = new DriverAggregate("d1", DriverStatus.Reserved, 2, r, t);
        Assert.False(aggregate.TryReleaseExact(Guid.Empty, t));
        Assert.False(aggregate.TryReleaseExact(r, Guid.Empty));
        Assert.Equal(DriverStatus.Reserved, aggregate.Status);
        Assert.Equal(2, aggregate.Version);
    }

    [Fact]
    public void ReleaseExact_NonReserved_RejectedWithoutMutation()
    {
        foreach (var status in new[] { DriverStatus.Offline, DriverStatus.Available, DriverStatus.OnTrip })
        {
            var aggregate = new DriverAggregate("d1", status, 4);
            Assert.False(aggregate.TryReleaseExact(Guid.NewGuid(), Guid.NewGuid()));
            Assert.Equal(status, aggregate.Status);
            Assert.Equal(4, aggregate.Version);
        }
    }

    [Fact]
    public void ReleaseExact_SecondReleaseWithoutReserve_Fails()
    {
        var r = Guid.NewGuid();
        var t = Guid.NewGuid();
        var aggregate = new DriverAggregate("d1", DriverStatus.Reserved, 0, r, t);
        Assert.True(aggregate.TryReleaseExact(r, t));
        Assert.False(aggregate.TryReleaseExact(r, t));
        Assert.Equal(1, aggregate.Version);
    }

    [Fact]
    public void StructuralRelease_UnchangedByW7Extension()
    {
        // The W4 structural guard keeps its exact behavior; production uses
        // TryReleaseExact. Both agree on the AVAILABLE target for the
        // identity-less path.
        var aggregate = new DriverAggregate("d1", DriverStatus.Reserved, 0);
        Assert.True(aggregate.TryRelease());
        Assert.Equal(DriverStatus.Available, aggregate.Status);
        Assert.Equal(1, aggregate.Version);
    }

    [Fact]
    public async Task Validation_BlankOrEmpty_FailsBeforeSideEffect()
    {
        var svc = DriverBuilders.ReleaseService(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<DriverDbContext>().Options);

        var blank = await svc.ReleaseAsync(DriverBuilders.Release("", Guid.NewGuid(), Guid.NewGuid()));
        Assert.IsType<ReleaseDriverOutcome.ValidationFailure>(blank);

        var emptyTrip = await svc.ReleaseAsync(DriverBuilders.Release("d1", Guid.Empty, Guid.NewGuid()));
        Assert.IsType<ReleaseDriverOutcome.ValidationFailure>(emptyTrip);

        var emptyReservation = await svc.ReleaseAsync(DriverBuilders.Release("d1", Guid.NewGuid(), Guid.Empty));
        Assert.IsType<ReleaseDriverOutcome.ValidationFailure>(emptyReservation);
    }

    [Theory]
    [InlineData("released")]
    [InlineData("rejected")]
    [InlineData("expired")]
    [InlineData("cancelled")]
    [InlineData("rescue")]
    public void BoundedReasons_Accepted(string reason)
    {
        Assert.True(DriverHistoryReasons.IsAllowed(reason));
    }

    [Theory]
    [InlineData("RELEASED")]
    [InlineData("anything-else")]
    [InlineData("")]
    public void UnboundedReasons_Rejected(string reason)
    {
        Assert.False(DriverHistoryReasons.IsAllowed(reason));
    }

    [Fact]
    public async Task Validation_UnboundedReason_FailsBeforeSideEffect()
    {
        var svc = DriverBuilders.ReleaseService(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<DriverDbContext>().Options);
        var outcome = await svc.ReleaseAsync(
            DriverBuilders.Release("d1", Guid.NewGuid(), Guid.NewGuid(), "force-availability"));
        var failure = Assert.IsType<ReleaseDriverOutcome.ValidationFailure>(outcome);
        Assert.Contains("releaseReason", failure.Reason);
    }

    [Fact]
    public async Task GoOfflineValidation_BlankOrNegative_FailsBeforeSideEffect()
    {
        var svc = DriverBuilders.GoOfflineService(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<DriverDbContext>().Options);
        Assert.IsType<GoOfflineOutcome.ValidationFailure>(
            await svc.GoOfflineAsync(DriverBuilders.GoOffline("", 0)));
        Assert.IsType<GoOfflineOutcome.ValidationFailure>(
            await svc.GoOfflineAsync(DriverBuilders.GoOffline("d1", -1)));
    }

    [Fact]
    public async Task QueryValidation_BlankOrEmpty_FailsBeforeSideEffect()
    {
        var svc = DriverBuilders.QueryService(
            new Microsoft.EntityFrameworkCore.DbContextOptionsBuilder<DriverDbContext>().Options);
        Assert.IsType<QueryReservationOutcome.ValidationFailure>(
            await svc.QueryAsync(DriverBuilders.Query("", Guid.NewGuid(), Guid.NewGuid())));
        Assert.IsType<QueryReservationOutcome.ValidationFailure>(
            await svc.QueryAsync(DriverBuilders.Query("d1", Guid.Empty, Guid.NewGuid())));
        Assert.IsType<QueryReservationOutcome.ValidationFailure>(
            await svc.QueryAsync(DriverBuilders.Query("d1", Guid.NewGuid(), Guid.Empty)));
    }
}
