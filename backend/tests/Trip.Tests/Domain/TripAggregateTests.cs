using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Pure domain tests: no Docker, no database, no EF, no web host.
public sealed class TripAggregateTests
{
    private static readonly Guid TripId = Guid.Parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private static GeoPoint Pickup() => new(10.772, 106.698);

    private static GeoPoint Dropoff() => new(10.818, 106.652);

    private static FareSnapshot Fare() => new(185000, "VND", "v1", CreatedAt);

    [Fact]
    public void Create_ValidTrip_EstablishesInitialAuthority()
    {
        var trip = Trip.Domain.Trip.Create(TripId, "rider-aggregate-001", Pickup(), Dropoff(), Fare(), CreatedAt);

        Assert.Equal(TripId, trip.TripId);
        Assert.Equal("rider-aggregate-001", trip.RiderId);
        Assert.Equal(TripState.Matching, trip.State);
        Assert.Equal(0, trip.MatchingRound);
        Assert.Equal(1, trip.Version);
        Assert.Equal(10.772, trip.Pickup.Latitude);
        Assert.Equal(106.652, trip.Dropoff.Longitude);
        Assert.Equal(185000, trip.Fare.AmountMinor);
        Assert.Equal("VND", trip.Fare.Currency);
        Assert.Equal(CreatedAt, trip.CreatedAt);
        Assert.Equal(CreatedAt, trip.UpdatedAt);
    }

    [Fact]
    public void Create_NewTrip_AlwaysStartsAtVersionOne()
    {
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider", Pickup(), Dropoff(), Fare(), CreatedAt);

        Assert.Equal(1, trip.Version);
    }

    [Theory]
    [InlineData(" ")]
    public void Create_RejectsInvalidRider(string riderId)
    {
        Assert.ThrowsAny<Exception>(() =>
            Trip.Domain.Trip.Create(TripId, riderId, Pickup(), Dropoff(), Fare(), CreatedAt));
    }

    [Fact]
    public void Create_RejectsEmptyTripId()
    {
        Assert.Throws<ArgumentException>(() =>
            Trip.Domain.Trip.Create(Guid.Empty, "rider", Pickup(), Dropoff(), Fare(), CreatedAt));
    }

    [Fact]
    public void Create_RejectsNullPickup()
    {
        Assert.Throws<ArgumentNullException>(() =>
            Trip.Domain.Trip.Create(TripId, "rider", null!, Dropoff(), Fare(), CreatedAt));
    }

    [Fact]
    public void Create_RejectsNullDropoff()
    {
        Assert.Throws<ArgumentNullException>(() =>
            Trip.Domain.Trip.Create(TripId, "rider", Pickup(), null!, Fare(), CreatedAt));
    }

    [Fact]
    public void Create_RejectsNullFareSnapshot()
    {
        Assert.Throws<ArgumentNullException>(() =>
            Trip.Domain.Trip.Create(TripId, "rider", Pickup(), Dropoff(), null!, CreatedAt));
    }

    [Fact]
    public void Rehydrate_RejectsNegativeMatchingRound()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            Trip.Domain.Trip.Rehydrate(
                TripId, "rider", TripState.Matching, -1, 1,
                Pickup(), Dropoff(), Fare(), CreatedAt, CreatedAt));
    }

    [Fact]
    public void Rehydrate_PreservesPersistedFacts_WithoutIncrement()
    {
        var created = new DateTime(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);
        var updated = new DateTime(2026, 9, 30, 8, 5, 0, DateTimeKind.Utc);

        var trip = Trip.Domain.Trip.Rehydrate(
            TripId, "rider-aggregate-002", TripState.DriverAccepted, 0, 4,
            Pickup(), Dropoff(), Fare(), created, updated);

        Assert.Equal(TripState.DriverAccepted, trip.State);
        Assert.Equal(4, trip.Version);
        Assert.Equal(185000, trip.Fare.AmountMinor);
        Assert.Equal(created, trip.CreatedAt);
        Assert.Equal(updated, trip.UpdatedAt);
    }

    [Fact]
    public void Rehydrate_RejectsPreAuthorityVersion()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            Trip.Domain.Trip.Rehydrate(
                TripId, "rider", TripState.Matching, 0, 0,
                Pickup(), Dropoff(), Fare(), CreatedAt, CreatedAt));
    }

    [Fact]
    public void SuccessfulMutation_AdvancesVersionExactlyOnce_AndFreezesFare()
    {
        var trip = Trip.Domain.Trip.Create(TripId, "rider", Pickup(), Dropoff(), Fare(), CreatedAt);
        var fareBefore = trip.Fare;
        var later = new DateTime(2026, 9, 30, 8, 10, 0, DateTimeKind.Utc);

        TripTestTransitions.TransitionTo(trip, TripState.DriverReserved, later);

        Assert.Equal(2, trip.Version);
        Assert.Equal(TripState.DriverReserved, trip.State);
        Assert.Equal(later, trip.UpdatedAt);
        Assert.Equal(fareBefore, trip.Fare);
        Assert.Equal(185000, trip.Fare.AmountMinor);
    }

    [Fact]
    public void IdempotentNoOp_SameState_DoesNotAdvanceVersion()
    {
        var trip = Trip.Domain.Trip.Create(TripId, "rider", Pickup(), Dropoff(), Fare(), CreatedAt);

        TripTestTransitions.TransitionTo(trip, TripState.Matching, CreatedAt.AddMinutes(5));

        Assert.Equal(1, trip.Version);
        Assert.Equal(TripState.Matching, trip.State);
        Assert.Equal(CreatedAt, trip.UpdatedAt);
    }

    [Fact]
    public void RejectedTerminalTransition_LeavesStateVersionFareUnchanged()
    {
        var trip = Trip.Domain.Trip.Rehydrate(
            TripId, "rider", TripState.Completed, 0, 7,
            Pickup(), Dropoff(), Fare(), CreatedAt, CreatedAt);

        Assert.Throws<InvalidOperationException>(() =>
            TripTestTransitions.TransitionTo(trip, TripState.Matching, CreatedAt.AddMinutes(1)));

        Assert.Equal(TripState.Completed, trip.State);
        Assert.Equal(7, trip.Version);
        Assert.Equal(185000, trip.Fare.AmountMinor);
    }
}
