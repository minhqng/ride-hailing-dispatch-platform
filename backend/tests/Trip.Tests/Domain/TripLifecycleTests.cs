using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// W05 Trip business lifecycle matrix (docs/01 §3.2; docs/05A §9 A-W05-01..03).
// Pure domain: no Docker, no EF, no web host. Every test asserts observable
// invariants: state, assignment snapshot, Version/no-mutation, fare freeze.
public sealed class TripLifecycleTests
{
    private static readonly DateTime T0 = new(2026, 10, 1, 8, 0, 0, DateTimeKind.Utc);
    private static DateTime At(int minutes) => T0.AddMinutes(minutes);

    private static readonly string DriverA = "driver-a-001";
    private static readonly string DriverB = "driver-b-002";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private const string PayKey = "pay-op-001";
    private const string PayKey2 = "pay-op-002";

    private static Trip.Domain.Trip NewTrip(string rider = "rider-w5-001") =>
        Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

    private static Trip.Domain.Trip ReservedTrip()
    {
        var t = NewTrip();
        Assert.True(t.RecordDriverReservation(DriverA, ResA, 0, At(1)));
        return t;
    }

    private static Trip.Domain.Trip AcceptedTrip()
    {
        var t = ReservedTrip();
        Assert.True(t.RecordDriverAccepted(DriverA, ResA, 0, At(2)));
        return t;
    }

    private static Trip.Domain.Trip ReadyTrip()
    {
        var t = AcceptedTrip();
        Assert.True(t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(3)));
        return t;
    }

    private static Trip.Domain.Trip RecoveringTrip()
    {
        var t = ReadyTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(4)));
        return t;
    }

    private static Trip.Domain.Trip InProgressTrip()
    {
        var t = ReadyTrip();
        Assert.True(t.StartTrip(DriverA, ResA, 0, At(4)));
        return t;
    }

    // --- Legal progression ---

    [Fact]
    public void FullHappyPath_MATCHING_to_COMPLETED()
    {
        var t = NewTrip();
        Assert.Equal(TripState.Matching, t.State);
        Assert.Equal(1, t.Version);

        Assert.False(t.StartMatching(At(0))); // readiness guard, no mutation
        Assert.Equal(1, t.Version);

        Assert.True(t.RecordDriverReservation(DriverA, ResA, 0, At(1)));
        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
        Assert.Equal(2, t.Version);

        Assert.True(t.RecordDriverAccepted(DriverA, ResA, 0, At(2)));
        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.Equal(3, t.Version);

        Assert.True(t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(3)));
        Assert.Equal(TripState.ReadyToStart, t.State);
        Assert.True(t.IsPaymentAuthorized);
        Assert.Equal(PayKey, t.PaymentOperationKey);
        Assert.Equal(4, t.Version);

        Assert.True(t.StartTrip(DriverA, ResA, 0, At(4)));
        Assert.Equal(TripState.InProgress, t.State);
        Assert.Equal(5, t.Version);

        Assert.True(t.CompleteTrip(DriverA, ResA, 0, At(5)));
        Assert.Equal(TripState.Completed, t.State);
        Assert.Equal(6, t.Version);

        // Assignment retained for evidence; fare frozen throughout.
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
        Assert.Equal(185000, t.Fare.AmountMinor);
    }

    [Fact]
    public void RejectPath_ReturnsToMatching_ThenReservesAgain()
    {
        var t = ReservedTrip();
        Assert.True(t.ReturnToMatchingAfterGuardedRelease(DriverA, ResA, 0, At(3)));
        Assert.Equal(TripState.Matching, t.State);
        Assert.Null(t.AssignedDriverId);
        Assert.Null(t.ReservationId);
        Assert.False(t.IsPaymentAuthorized);

        // Same round, next candidate may reserve (guarded-release/rematch).
        Assert.True(t.RecordDriverReservation(DriverB, ResB, 0, At(4)));
        Assert.Equal(DriverB, t.AssignedDriverId);
        Assert.Equal(ResB, t.ReservationId);
    }

    [Fact]
    public void MatchingFailed_FromMatching_Terminal()
    {
        var t = NewTrip();
        Assert.True(t.MarkMatchingFailed(At(1)));
        Assert.Equal(TripState.MatchFailed, t.State);
        Assert.Null(t.AssignedDriverId);
    }

    // --- Cancel paths ---

    public static IEnumerable<object[]> CancelAllowedSources()
    {
        yield return new object[] { "matching", };
        yield return new object[] { "reserved", };
        yield return new object[] { "accepted", };
        yield return new object[] { "ready", };
        yield return new object[] { "recovering", };
    }

    [Theory]
    [MemberData(nameof(CancelAllowedSources))]
    public void CancelBeforeStart_FromAllowedStates_TerminalWithIntent(string source)
    {
        Trip.Domain.Trip t = source switch
        {
            "matching" => NewTrip(),
            "reserved" => ReservedTrip(),
            "accepted" => AcceptedTrip(),
            "ready" => ReadyTrip(),
            "recovering" => RecoveringTrip(),
            _ => throw new InvalidOperationException(),
        };
        var versionBefore = t.Version;

        var outcome = t.CancelBeforeStart(At(10));
        Assert.True(outcome.Applied);
        Assert.Equal(TripState.Cancelled, t.State);
        Assert.Equal(versionBefore + 1, t.Version);

        if (source == "matching")
        {
            Assert.False(outcome.Compensation.DriverReleaseNeeded);
            Assert.False(outcome.Compensation.PaymentVoidNeeded);
            Assert.Equal(TripCompensationIntent.None, outcome.Compensation);
        }
        else
        {
            Assert.True(outcome.Compensation.DriverReleaseNeeded);
            Assert.Equal(DriverA, outcome.Compensation.DriverId);
            Assert.Equal(ResA, outcome.Compensation.ReservationId);
            // Assignment retained on the Trip for exact cleanup.
            Assert.Equal(DriverA, t.AssignedDriverId);
            Assert.Equal(ResA, t.ReservationId);
        }

        if (source is "ready" or "recovering")
        {
            Assert.True(outcome.Compensation.PaymentVoidNeeded);
            Assert.Equal(PayKey, outcome.Compensation.PaymentOperationKey);
        }
        else
        {
            Assert.False(outcome.Compensation.PaymentVoidNeeded);
        }
    }

    [Fact]
    public void CancelBeforeStart_FromMatching_NoCompensation()
    {
        var t = NewTrip();
        var outcome = t.CancelBeforeStart(At(1));
        Assert.True(outcome.Applied);
        Assert.Equal(TripCompensationIntent.None, outcome.Compensation);
    }

    [Fact]
    public void CancelBeforeStart_AlreadyCancelled_ReplayNoOp()
    {
        var t = NewTrip();
        var first = t.CancelBeforeStart(At(1));
        Assert.True(first.Applied);
        var version = t.Version;

        var second = t.CancelBeforeStart(At(2));
        Assert.False(second.Applied);
        Assert.Equal(version, t.Version);
        Assert.Equal(TripState.Cancelled, t.State);
    }

    // F-03 LOW hardening: a repeated cancel replays with Applied=false and the
    // SAME compensation intent, so retried cleanup stays exact and fenced.
    [Theory]
    [InlineData("matching")]
    [InlineData("reserved")]
    [InlineData("accepted")]
    [InlineData("ready")]
    [InlineData("recovering")]
    public void CancelBeforeStart_ReplayPreservesExactIntent(string source)
    {
        Trip.Domain.Trip t = source switch
        {
            "matching" => NewTrip(),
            "reserved" => ReservedTrip(),
            "accepted" => AcceptedTrip(),
            "ready" => ReadyTrip(),
            "recovering" => RecoveringTrip(),
            _ => throw new InvalidOperationException(),
        };

        var first = t.CancelBeforeStart(At(10));
        Assert.True(first.Applied);
        var version = t.Version;

        var second = t.CancelBeforeStart(At(11));
        Assert.False(second.Applied);
        Assert.Equal(first.Compensation, second.Compensation);
        Assert.Equal(version, t.Version);
        Assert.Equal(TripState.Cancelled, t.State);
    }

    [Theory]
    [InlineData(TripState.InProgress)]
    [InlineData(TripState.Completed)]
    [InlineData(TripState.MatchFailed)]
    public void CancelBeforeStart_FromIllegalStates_RejectedWithoutMutation(TripState source)
    {
        var t = source switch
        {
            TripState.InProgress => InProgressTrip(),
            TripState.Recovering => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.Recovering, 0, 3,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0,
                DriverA, ResA),
            TripState.Completed => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.Completed, 0, 6,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0,
                DriverA, ResA, true, PayKey),
            _ => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.MatchFailed, 0, 2,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0),
        };
        var version = t.Version;

        if (source == TripState.Completed || source == TripState.MatchFailed)
        {
            Assert.Throws<InvalidOperationException>(() => t.CancelBeforeStart(At(9)));
        }
        else
        {
            Assert.Throws<InvalidOperationException>(() => t.CancelBeforeStart(At(9)));
        }

        Assert.Equal(source, t.State);
        Assert.Equal(version, t.Version);
    }

    // --- Replay safety ---

    [Fact]
    public void RepeatedSameReservationAcceptance_IsReplayNoOp()
    {
        var t = ReservedTrip();
        Assert.True(t.RecordDriverAccepted(DriverA, ResA, 0, At(2)));
        var version = t.Version;
        var updated = t.UpdatedAt;

        Assert.False(t.RecordDriverAccepted(DriverA, ResA, 0, At(3)));
        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.Equal(version, t.Version);
        Assert.Equal(updated, t.UpdatedAt);
    }

    [Fact]
    public void RepeatedSameReservation_IsReplayNoOp()
    {
        var t = NewTrip();
        Assert.True(t.RecordDriverReservation(DriverA, ResA, 0, At(1)));
        var version = t.Version;
        var updated = t.UpdatedAt;

        Assert.False(t.RecordDriverReservation(DriverA, ResA, 0, At(2)));

        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(version, t.Version);
        Assert.Equal(updated, t.UpdatedAt);
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
    }

    [Fact]
    public void DifferentReservationAcceptance_IsRejectedNotReplay()
    {
        var t = ReservedTrip();
        var version = t.Version;

        var ex = Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverB, ResB, 0, At(2)));
        Assert.Contains("current assignment", ex.Message);
        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(version, t.Version);
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
    }

    [Fact]
    public void StaleMatchingRoundAcceptance_RejectedWithoutMutation()
    {
        var t = ReservedTrip();
        var version = t.Version;

        var ex = Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverA, ResA, 1, At(2)));
        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void WrongDriverAcceptance_Rejected()
    {
        var t = ReservedTrip();
        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverB, ResA, 0, At(2)));
        Assert.Equal(DriverA, t.AssignedDriverId);
    }

    [Fact]
    public void RepeatedPaymentAuthorization_SameKey_IsReplay()
    {
        var t = ReadyTrip();
        var version = t.Version;

        Assert.False(t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(9)));
        Assert.Equal(version, t.Version);
        Assert.True(t.IsPaymentAuthorized);
    }

    [Fact]
    public void RepeatedPaymentAuthorization_DifferentKey_Rejected()
    {
        var t = ReadyTrip();
        var version = t.Version;

        Assert.Throws<InvalidOperationException>(() =>
            t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey2, At(9)));
        Assert.Equal(PayKey, t.PaymentOperationKey);
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void DuplicateStartTrip_SameAssignment_IsReplay()
    {
        var t = InProgressTrip();
        var version = t.Version;

        Assert.False(t.StartTrip(DriverA, ResA, 0, At(9)));
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void DuplicateCompleteTrip_SameAssignment_IsReplay()
    {
        var t = InProgressTrip();
        Assert.True(t.CompleteTrip(DriverA, ResA, 0, At(5)));
        var version = t.Version;

        Assert.False(t.CompleteTrip(DriverA, ResA, 0, At(6)));
        Assert.Equal(version, t.Version);
        Assert.Equal(TripState.Completed, t.State);
    }

    // --- Illegal transitions ---

    [Fact]
    public void StartTrip_BeforePaymentAuthorization_RejectedWithoutMutation()
    {
        var t = AcceptedTrip();
        var version = t.Version;

        var ex = Assert.Throws<InvalidOperationException>(() =>
            t.StartTrip(DriverA, ResA, 0, At(4)));
        Assert.Contains("READY_TO_START", ex.Message);
        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.Equal(version, t.Version);
        Assert.False(t.IsPaymentAuthorized);
    }

    [Fact]
    public void StartTrip_FromMatching_Rejected()
    {
        var t = NewTrip();
        Assert.Throws<InvalidOperationException>(() => t.StartTrip(DriverA, ResA, 0, At(1)));
        Assert.Equal(1, t.Version);
    }

    [Fact]
    public void CompleteTrip_BeforeLegalStart_Rejected()
    {
        var t = ReadyTrip();
        Assert.Throws<InvalidOperationException>(() => t.CompleteTrip(DriverA, ResA, 0, At(5)));
        Assert.Equal(TripState.ReadyToStart, t.State);
    }

    [Fact]
    public void MarkMatchingFailed_AfterReservation_Rejected()
    {
        var t = ReservedTrip();
        var version = t.Version;
        Assert.Throws<InvalidOperationException>(() => t.MarkMatchingFailed(At(3)));
        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void MarkMatchingFailed_AfterAcceptance_Rejected()
    {
        var t = AcceptedTrip();
        Assert.Throws<InvalidOperationException>(() => t.MarkMatchingFailed(At(3)));
        Assert.Equal(TripState.DriverAccepted, t.State);
    }

    [Fact]
    public void MarkPaymentAuthorized_FromIllegalStates_Rejected()
    {
        var matching = NewTrip();
        Assert.Throws<InvalidOperationException>(() =>
            matching.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(1)));

        var reserved = ReservedTrip();
        Assert.Throws<InvalidOperationException>(() =>
            reserved.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(2)));

        var ready = ReadyTrip();
        // Different assignment over authorized state is not replay.
        Assert.Throws<InvalidOperationException>(() =>
            ready.MarkPaymentAuthorized(DriverB, ResB, 0, PayKey, At(9)));
    }

    [Fact]
    public void MarkPaymentAuthorized_AfterTerminal_Rejected()
    {
        var t = InProgressTrip();
        Assert.True(t.CompleteTrip(DriverA, ResA, 0, At(5)));
        Assert.Throws<InvalidOperationException>(() =>
            t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(6)));
    }

    [Fact]
    public void StaleReservationCannotOverwriteCurrentAssignment()
    {
        var t = ReservedTrip();
        // Different reservation over current assignment is never replay.
        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverReservation(DriverB, ResB, 0, At(5)));
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
    }

    [Fact]
    public void StaleDriverAcceptanceCannotResurrectReleasedAssignment()
    {
        var t = ReservedTrip();
        Assert.True(t.ReturnToMatchingAfterGuardedRelease(DriverA, ResA, 0, At(3)));
        Assert.Equal(TripState.Matching, t.State);

        // Old assignment evidence after release: round matches but state is
        // MATCHING with no assignment, so accept is illegal (not a resurrection).
        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverA, ResA, 0, At(4)));
        Assert.Null(t.AssignedDriverId);
    }

    [Fact]
    public void TerminalTripCannotRegainDriver()
    {
        var t = InProgressTrip();
        Assert.True(t.CompleteTrip(DriverA, ResA, 0, At(5)));

        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverReservation(DriverB, ResB, 0, At(6)));
        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverA, ResA, 0, At(6)));
        Assert.Throws<InvalidOperationException>(() =>
            t.StartTrip(DriverA, ResA, 0, At(6)));
        Assert.Equal(TripState.Completed, t.State);
    }

    // --- Terminal monotonicity (W05 intent surface) ---

    public static IEnumerable<object[]> TerminalReplayCases()
    {
        yield return new object[] { TripState.Completed, };
        yield return new object[] { TripState.Cancelled, };
        yield return new object[] { TripState.MatchFailed, };
    }

    [Theory]
    [MemberData(nameof(TerminalReplayCases))]
    public void TerminalReplay_SameState_NoMutation(TripState terminal)
    {
        Trip.Domain.Trip t = terminal switch
        {
            TripState.Completed => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.Completed, 0, 6,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0,
                DriverA, ResA, true, PayKey),
            TripState.Cancelled => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.Cancelled, 0, 3,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0),
            _ => Trip.Domain.Trip.Rehydrate(
                Guid.NewGuid(), "r", TripState.MatchFailed, 0, 2,
                new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
                new FareSnapshot(185000, "VND", "v1", T0), T0, T0),
        };

        if (terminal == TripState.Completed)
        {
            Assert.False(t.CompleteTrip(DriverA, ResA, 0, At(9)));
        }
        else if (terminal == TripState.Cancelled)
        {
            var outcome = t.CancelBeforeStart(At(9));
            Assert.False(outcome.Applied);
        }
        else
        {
            Assert.False(t.MarkMatchingFailed(At(9)));
        }

        Assert.Equal(terminal, t.State);
    }

    // --- Invalid identity ---

    [Theory]
    [InlineData("", "empty driver")]
    [InlineData("   ", "whitespace driver")]
    public void RecordReservation_InvalidDriver_RejectedBeforeMutation(string driver, string _)
    {
        var t = NewTrip();
        Assert.ThrowsAny<Exception>(() => t.RecordDriverReservation(driver, ResA, 0, At(1)));
        Assert.Equal(TripState.Matching, t.State);
        Assert.Equal(1, t.Version);
        Assert.Null(t.AssignedDriverId);
    }

    [Fact]
    public void RecordReservation_EmptyReservationId_Rejected()
    {
        var t = NewTrip();
        Assert.Throws<ArgumentException>(() => t.RecordDriverReservation(DriverA, Guid.Empty, 0, At(1)));
        Assert.Equal(1, t.Version);
    }

    [Fact]
    public void RecordReservation_NegativeRound_Rejected()
    {
        var t = NewTrip();
        Assert.Throws<ArgumentOutOfRangeException>(() => t.RecordDriverReservation(DriverA, ResA, -1, At(1)));
        Assert.Equal(1, t.Version);
    }

    [Fact]
    public void MarkPaymentAuthorized_EmptyOperationKey_Rejected()
    {
        var t = AcceptedTrip();
        Assert.ThrowsAny<Exception>(() => t.MarkPaymentAuthorized(DriverA, ResA, 0, "", At(3)));
        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.False(t.IsPaymentAuthorized);
    }

    [Fact]
    public void StaleRoundReservation_Rejected()
    {
        var t = NewTrip();
        var ex = Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverReservation(DriverA, ResA, 7, At(1)));
        Assert.Contains("Stale matching round", ex.Message);
        Assert.Equal(1, t.Version);
        Assert.Null(t.AssignedDriverId);
    }

    // --- Assignment snapshot + fare stability ---

    [Fact]
    public void AssignmentSnapshot_CorrectThroughLifecycle()
    {
        var t = NewTrip();
        Assert.Null(t.AssignedDriverId);
        Assert.Null(t.ReservationId);

        t.RecordDriverReservation(DriverA, ResA, 0, At(1));
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);

        t.RecordDriverAccepted(DriverA, ResA, 0, At(2));
        Assert.Equal(DriverA, t.AssignedDriverId);

        t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(3));
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.True(t.IsPaymentAuthorized);

        var fareBefore = t.Fare;
        t.StartTrip(DriverA, ResA, 0, At(4));
        Assert.Equal(fareBefore, t.Fare);
        t.CompleteTrip(DriverA, ResA, 0, At(5));
        Assert.Equal(fareBefore, t.Fare);
    }

    [Fact]
    public void NoMutationOnRejectedStaleOperation_VersionAndTimestampsFrozen()
    {
        var t = ReadyTrip();
        var version = t.Version;
        var updated = t.UpdatedAt;
        var fare = t.Fare;

        Assert.Throws<InvalidOperationException>(() =>
            t.RecordDriverAccepted(DriverB, ResB, 0, At(9)));
        Assert.Throws<InvalidOperationException>(() =>
            t.MarkPaymentAuthorized(DriverB, ResB, 0, PayKey2, At(9)));
        Assert.Throws<InvalidOperationException>(() =>
            t.StartTrip(DriverB, ResB, 0, At(9)));

        Assert.Equal(TripState.ReadyToStart, t.State);
        Assert.Equal(version, t.Version);
        Assert.Equal(updated, t.UpdatedAt);
        Assert.Equal(fare, t.Fare);
        Assert.Equal(DriverA, t.AssignedDriverId);
    }
}
