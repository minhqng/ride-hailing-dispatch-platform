using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Structural terminal-monotonicity proof (RHI-004) without pretending W5
// workflows exist: every terminal state x every active target must be rejected
// with state, Version and fare unchanged. Uses the narrow internal domain seam.
public sealed class TerminalMonotonicityTests
{
    private static readonly DateTime CreatedAt = new(2026, 9, 30, 8, 0, 0, DateTimeKind.Utc);

    private static readonly TripState[] TerminalStates =
    [
        TripState.Completed,
        TripState.Cancelled,
        TripState.MatchFailed,
    ];

    private static readonly TripState[] ActiveStates =
    [
        TripState.Matching,
        TripState.DriverReserved,
        TripState.DriverAccepted,
        TripState.ReadyToStart,
        TripState.Recovering,
        TripState.InProgress,
    ];

    public static IEnumerable<object[]> TerminalByActiveCases()
    {
        foreach (var terminal in TerminalStates)
        {
            foreach (var active in ActiveStates)
            {
                yield return [terminal, active];
            }
        }
    }

    [Theory]
    [MemberData(nameof(TerminalByActiveCases))]
    public void TerminalState_CannotTransitionToActive(TripState terminal, TripState active)
    {
        var trip = Trip.Domain.Trip.Rehydrate(
            Guid.NewGuid(), "rider", terminal, 0, 5,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", CreatedAt), CreatedAt, CreatedAt);

        var ex = Assert.Throws<InvalidOperationException>(() =>
            TripTestTransitions.TransitionTo(trip, active, CreatedAt.AddMinutes(1)));

        Assert.Contains("Terminal Trip", ex.Message);
        Assert.Equal(terminal, trip.State);
        Assert.Equal(5, trip.Version);
        Assert.Equal(185000, trip.Fare.AmountMinor);
        Assert.Equal(CreatedAt, trip.UpdatedAt);
    }

    [Theory]
    [InlineData(TripState.Completed, TripState.Matching)] // Completed_CannotCancel intent: terminal never reopens
    [InlineData(TripState.Completed, TripState.InProgress)] // Completed_CannotStartAgain intent
    [InlineData(TripState.Cancelled, TripState.DriverAccepted)] // Cancelled_CannotAcceptDriver intent
    [InlineData(TripState.MatchFailed, TripState.DriverReserved)] // MatchFailed_CannotRecordReservation intent
    public void RequiredInvariantIntents_Hold(TripState terminal, TripState target)
    {
        var trip = Trip.Domain.Trip.Rehydrate(
            Guid.NewGuid(), "rider", terminal, 0, 3,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", CreatedAt), CreatedAt, CreatedAt);

        Assert.Throws<InvalidOperationException>(() =>
            TripTestTransitions.TransitionTo(trip, target, CreatedAt));

        Assert.Equal(terminal, trip.State);
        Assert.Equal(3, trip.Version);
    }

    [Fact]
    public void TerminalSet_IsExactlyCompletedCancelledMatchFailed()
    {
        foreach (var state in Enum.GetValues<TripState>())
        {
            var expected = state is TripState.Completed or TripState.Cancelled or TripState.MatchFailed;
            Assert.Equal(expected, TripStateRules.IsTerminal(state));
        }
    }

    [Fact]
    public void CanonicalStateNames_RoundtripExactly()
    {
        foreach (var state in Enum.GetValues<TripState>())
        {
            var name = TripStateRules.ToCanonicalName(state);
            Assert.Equal(state, TripStateRules.ParseCanonicalName(name));
        }
    }

    [Fact]
    public void UnknownPersistedState_FailsClosed()
    {
        Assert.Throws<InvalidOperationException>(() => TripStateRules.ParseCanonicalName("WARP_SPEED"));
    }
}
