using Trip.Domain;

namespace Trip.Tests.Reliability;

// W13/W14 terminal reliability: stale assignment, acceptance and start
// evidence arriving after a terminal outcome must be rejected without
// regressing state, Version, fare or the retained assignment evidence.
public sealed class TerminalMonotonicityReliabilityTests
{
    private static readonly DateTime T0 = new(2026, 11, 25, 8, 0, 0, DateTimeKind.Utc);
    private static DateTime At(int minutes) => T0.AddMinutes(minutes);

    private const string DriverA = "driver-reliability-a";
    private const string DriverB = "driver-reliability-b";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-2222-4222-8222-bbbbbbbbbbbb");

    [Fact]
    public void Stale_assignment_acceptance_and_start_evidence_cannot_regress_a_terminal_trip()
    {
        var completed = ReadyTrip();
        Assert.True(completed.StartTrip(DriverA, ResA, 0, At(4)));
        Assert.True(completed.CompleteTrip(DriverA, ResA, 0, At(5)));
        AssertTerminalInvariant(completed);

        var cancelled = AcceptedTrip();
        cancelled.CancelBeforeStart(At(3));
        AssertTerminalInvariant(cancelled);

        var matchFailed = NewTrip();
        Assert.True(matchFailed.MarkMatchingFailed(At(1)));
        AssertTerminalInvariant(matchFailed);
    }

    private static void AssertTerminalInvariant(Trip.Domain.Trip trip)
    {
        var terminalState = trip.State;
        var version = trip.Version;
        var fare = trip.Fare.AmountMinor;
        var driver = trip.AssignedDriverId;
        var reservation = trip.ReservationId;
        var updatedAt = trip.UpdatedAt;

        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverReservation(DriverB, ResB, 0, At(20)));
        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverAccepted(DriverA, ResA, 0, At(20)));
        Assert.Throws<InvalidOperationException>(() =>
            trip.StartTrip(DriverA, ResA, 0, At(20)));
        if (terminalState == TripState.Cancelled)
        {
            // CANCELLED cancellation is a canonical idempotent replay, not a
            // regression: it reports no new application and no mutation.
            var replay = trip.CancelBeforeStart(At(20));
            Assert.False(replay.Applied);
        }
        else
        {
            Assert.Throws<InvalidOperationException>(() =>
                trip.CancelBeforeStart(At(20)));
        }

        Assert.Equal(terminalState, trip.State);
        Assert.Equal(version, trip.Version);
        Assert.Equal(fare, trip.Fare.AmountMinor);
        Assert.Equal(driver, trip.AssignedDriverId);
        Assert.Equal(reservation, trip.ReservationId);
        Assert.Equal(updatedAt, trip.UpdatedAt);
    }

    private static Trip.Domain.Trip NewTrip() =>
        Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-reliability-terminal",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

    private static Trip.Domain.Trip AcceptedTrip()
    {
        var trip = NewTrip();
        Assert.True(trip.RecordDriverReservation(DriverA, ResA, 0, At(1)));
        Assert.True(trip.RecordDriverAccepted(DriverA, ResA, 0, At(2)));
        return trip;
    }

    private static Trip.Domain.Trip ReadyTrip()
    {
        var trip = AcceptedTrip();
        Assert.True(trip.MarkPaymentAuthorized(DriverA, ResA, 0, "reliability-pay-op", At(3)));
        return trip;
    }
}
