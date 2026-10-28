using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// W11 Ride Rescue domain contract (docs/01 §4.5 RHI-026/027/028, §6.9;
// docs/05A §15.4 A-W11-M01..M08). Pure domain: no Docker, no EF, no web host.
// Every assertion covers observable authority: same Trip/fare, superseded
// assignment retained, round advance only on conclusive cleanup, one rescue
// cycle, and no mutation on rejection.
public sealed class TripRescueDomainTests
{
    private static readonly DateTime T0 = new(2026, 10, 25, 8, 0, 0, DateTimeKind.Utc);
    private static DateTime At(int minutes) => T0.AddMinutes(minutes);

    private static readonly string DriverA = "driver-a-001";
    private static readonly string DriverB = "driver-b-002";
    private static readonly Guid ResA = Guid.Parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static readonly Guid ResB = Guid.Parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private const string PayKey = "pay-op-001";

    private static Trip.Domain.Trip NewTrip() =>
        Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider-w11-001",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

    private static Trip.Domain.Trip AcceptedTrip()
    {
        var t = NewTrip();
        Assert.True(t.RecordDriverReservation(DriverA, ResA, 0, At(1)));
        Assert.True(t.RecordDriverAccepted(DriverA, ResA, 0, At(2)));
        return t;
    }

    private static Trip.Domain.Trip ReadyTrip()
    {
        var t = AcceptedTrip();
        Assert.True(t.MarkPaymentAuthorized(DriverA, ResA, 0, PayKey, At(3)));
        return t;
    }

    private static Trip.Domain.Trip RecoveredTrip()
    {
        var t = ReadyTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(4)));
        Assert.True(t.ConcludeRescueRelease(DriverA, ResA, 0, At(5)));
        return t;
    }

    [Fact]
    public void StartRescue_from_accepted_retains_exact_superseded_assignment()
    {
        var t = AcceptedTrip();
        var before = t.Version;

        Assert.True(t.StartRescue(DriverA, ResA, 0, At(3)));

        Assert.Equal(TripState.Recovering, t.State);
        Assert.Equal(before + 1, t.Version);
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
        Assert.Equal(0, t.MatchingRound);
        Assert.Equal(1, t.RescueCount);
        Assert.Equal(At(3), t.PickupContextRevokedAt);
        Assert.False(t.IsPaymentAuthorized);
    }

    [Fact]
    public void StartRescue_from_ready_to_start_keeps_payment_truth_until_conclusive_cleanup()
    {
        var t = ReadyTrip();

        Assert.True(t.StartRescue(DriverA, ResA, 0, At(4)));

        Assert.Equal(TripState.Recovering, t.State);
        Assert.True(t.IsPaymentAuthorized);
        Assert.Equal(PayKey, t.PaymentOperationKey);
        Assert.Equal(At(4), t.PickupContextRevokedAt);
    }

    [Fact]
    public void StartRescue_rejects_in_progress_and_terminal_without_mutation()
    {
        var inProgress = ReadyTrip();
        Assert.True(inProgress.StartTrip(DriverA, ResA, 0, At(4)));
        var before = inProgress.Version;

        Assert.Throws<InvalidOperationException>(() =>
            inProgress.StartRescue(DriverA, ResA, 0, At(5)));
        Assert.Equal(TripState.InProgress, inProgress.State);
        Assert.Equal(before, inProgress.Version);
        Assert.Equal(0, inProgress.RescueCount);

        var cancelled = AcceptedTrip();
        cancelled.CancelBeforeStart(At(3));
        var cancelledVersion = cancelled.Version;
        Assert.Throws<InvalidOperationException>(() =>
            cancelled.StartRescue(DriverA, ResA, 0, At(4)));
        Assert.Equal(TripState.Cancelled, cancelled.State);
        Assert.Equal(cancelledVersion, cancelled.Version);
    }

    [Fact]
    public void StartRescue_rejects_foreign_or_stale_assignment()
    {
        var t = AcceptedTrip();
        var before = t.Version;

        Assert.Throws<InvalidOperationException>(() => t.StartRescue(DriverB, ResA, 0, At(3)));
        Assert.Throws<InvalidOperationException>(() => t.StartRescue(DriverA, ResB, 0, At(3)));
        Assert.Throws<InvalidOperationException>(() => t.StartRescue(DriverA, ResA, 1, At(3)));

        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.Equal(before, t.Version);
        Assert.Equal(0, t.RescueCount);
        Assert.Null(t.PickupContextRevokedAt);
    }

    [Fact]
    public void StartRescue_same_assignment_replay_is_noop()
    {
        var t = AcceptedTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(3)));
        var version = t.Version;

        Assert.False(t.StartRescue(DriverA, ResA, 0, At(4)));

        Assert.Equal(TripState.Recovering, t.State);
        Assert.Equal(version, t.Version);
        Assert.Equal(1, t.RescueCount);
        Assert.Equal(At(3), t.PickupContextRevokedAt);
    }

    [Fact]
    public void P0_rescue_limit_is_one_cycle_per_trip()
    {
        var t = RecoveredTrip();
        Assert.True(t.RecordDriverReservation(DriverB, ResB, 1, At(6)));
        Assert.True(t.RecordDriverAccepted(DriverB, ResB, 1, At(7)));
        var before = t.Version;

        var error = Assert.Throws<TripRescueLimitReachedException>(() =>
            t.StartRescue(DriverB, ResB, 1, At(8)));

        Assert.Equal(t.TripId, error.TripId);
        Assert.Equal(1, error.RescueCount);
        Assert.Equal(1, error.RescueLimit);
        Assert.Equal(TripState.DriverAccepted, t.State);
        Assert.Equal(before, t.Version);
        Assert.Equal(1, t.RescueCount);
    }

    [Fact]
    public void ConcludeRescueRelease_requires_recovering_and_exact_old_assignment()
    {
        var accepted = AcceptedTrip();
        Assert.Throws<InvalidOperationException>(() =>
            accepted.ConcludeRescueRelease(DriverA, ResA, 0, At(3)));

        var recovering = AcceptedTrip();
        Assert.True(recovering.StartRescue(DriverA, ResA, 0, At(3)));
        var before = recovering.Version;

        Assert.Throws<InvalidOperationException>(() =>
            recovering.ConcludeRescueRelease(DriverB, ResA, 0, At(4)));
        Assert.Throws<InvalidOperationException>(() =>
            recovering.ConcludeRescueRelease(DriverA, ResB, 0, At(4)));
        Assert.Throws<InvalidOperationException>(() =>
            recovering.ConcludeRescueRelease(DriverA, ResA, 1, At(4)));

        Assert.Equal(TripState.Recovering, recovering.State);
        Assert.Equal(before, recovering.Version);
        Assert.Equal(DriverA, recovering.AssignedDriverId);
        Assert.Equal(ResA, recovering.ReservationId);
    }

    [Fact]
    public void ConcludeRescueRelease_opens_newer_round_same_trip_and_fare()
    {
        var t = ReadyTrip();
        var tripId = t.TripId;
        var fareAmount = t.Fare.AmountMinor;
        var fareCurrency = t.Fare.Currency;
        var fareVersion = t.Fare.PriceVersion;
        var fareFrozenAt = t.Fare.FrozenAt;

        Assert.True(t.StartRescue(DriverA, ResA, 0, At(4)));
        Assert.True(t.ConcludeRescueRelease(DriverA, ResA, 0, At(5)));

        Assert.Equal(TripState.Matching, t.State);
        Assert.Equal(tripId, t.TripId);
        Assert.Equal(1, t.MatchingRound);
        Assert.Null(t.AssignedDriverId);
        Assert.Null(t.ReservationId);
        Assert.True(t.IsPaymentAuthorized);
        Assert.Equal(PayKey, t.PaymentOperationKey);
        Assert.Null(t.PickupContextRevokedAt);
        Assert.Equal(1, t.RescueCount);
        Assert.Equal(fareAmount, t.Fare.AmountMinor);
        Assert.Equal(fareCurrency, t.Fare.Currency);
        Assert.Equal(fareVersion, t.Fare.PriceVersion);
        Assert.Equal(fareFrozenAt, t.Fare.FrozenAt);

        // Duplicate conclusive evidence is a safe no-op.
        var version = t.Version;
        Assert.False(t.ConcludeRescueRelease(DriverA, ResA, 0, At(6)));
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void Stale_old_cleanup_cannot_advance_a_replacement_assignment()
    {
        var t = RecoveredTrip();
        Assert.True(t.RecordDriverReservation(DriverB, ResB, 1, At(6)));
        var before = t.Version;

        Assert.Throws<InvalidOperationException>(() =>
            t.ConcludeRescueRelease(DriverA, ResA, 0, At(7)));

        Assert.Equal(TripState.DriverReserved, t.State);
        Assert.Equal(DriverB, t.AssignedDriverId);
        Assert.Equal(ResB, t.ReservationId);
        Assert.Equal(1, t.MatchingRound);
        Assert.Equal(before, t.Version);
    }

    [Fact]
    public void Stale_old_start_and_matching_facts_cannot_advance_the_replacement_round()
    {
        var t = RecoveredTrip(); // MATCHING, round 1
        var matchingVersion = t.Version;
        Assert.False(t.RecordMatchingProgress(0, "S1", "OPEN", 1, At(6)));
        Assert.Equal(matchingVersion, t.Version);

        Assert.True(t.RecordDriverReservation(DriverB, ResB, 1, At(7)));
        Assert.True(t.RecordDriverAccepted(DriverB, ResB, 1, At(8)));
        Assert.True(t.MarkPaymentAuthorized(DriverB, ResB, 1, PayKey, At(9)));
        var readyVersion = t.Version;

        // Old Driver/reservation/round can never start the replacement ride.
        Assert.Throws<InvalidOperationException>(() =>
            t.StartTrip(DriverA, ResA, 0, At(10)));
        Assert.Equal(readyVersion, t.Version);

        // The replacement round's own exact assignment still starts normally.
        Assert.True(t.StartTrip(DriverB, ResB, 1, At(10)));
        Assert.Equal(TripState.InProgress, t.State);
    }

    [Fact]
    public void Start_is_rejected_while_the_superseded_assignment_is_recovering()
    {
        var t = ReadyTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(4)));
        var before = t.Version;

        Assert.Throws<InvalidOperationException>(() =>
            t.StartTrip(DriverA, ResA, 0, At(5)));

        Assert.Equal(TripState.Recovering, t.State);
        Assert.Equal(before, t.Version);
    }

    [Fact]
    public void Authorization_that_succeeds_during_recovery_is_recorded_without_starting_old_assignment()
    {
        var t = AcceptedTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(3)));

        Assert.True(t.RecordRescuePaymentAuthorization(DriverA, ResA, 0, PayKey, At(4)));

        Assert.Equal(TripState.Recovering, t.State);
        Assert.True(t.IsPaymentAuthorized);
        Assert.Equal(PayKey, t.PaymentOperationKey);
        Assert.Throws<InvalidOperationException>(() => t.StartTrip(DriverA, ResA, 0, At(5)));
    }

    [Fact]
    public void Failed_rescue_authorization_cancels_only_after_the_workflow_calls_terminal_intent()
    {
        var t = AcceptedTrip();
        Assert.True(t.StartRescue(DriverA, ResA, 0, At(3)));

        Assert.True(t.FailRescueAfterPaymentFailure(DriverA, ResA, 0, At(4)));

        Assert.Equal(TripState.Cancelled, t.State);
        Assert.Equal(TripCancellationReason.AuthorizationFailedDuringRescue, t.CancellationReason);
        Assert.Equal(DriverA, t.AssignedDriverId);
        Assert.Equal(ResA, t.ReservationId);
        Assert.False(t.IsPaymentAuthorized);
    }

    [Fact]
    public void Replacement_matching_failure_cancels_as_rescue_no_driver_and_requests_void()
    {
        var t = RecoveredTrip(); // MATCHING round 1, retained Trip-level authorization
        Assert.True(t.IsPaymentAuthorized);

        Assert.True(t.CancelAfterRescueNoDriver(At(6)));

        Assert.Equal(TripState.Cancelled, t.State);
        Assert.Equal(TripCancellationReason.RescueNoDriver, t.CancellationReason);
        Assert.Null(t.AssignedDriverId);
        Assert.Null(t.ReservationId);
        Assert.True(t.IsPaymentAuthorized);

        // Replay is a no-op; a Rider cancellation with another reason cannot be
        // relabelled by a late MatchingFailed fact.
        var version = t.Version;
        Assert.False(t.CancelAfterRescueNoDriver(At(7)));
        Assert.Equal(version, t.Version);
    }

    [Fact]
    public void Cancellation_with_retained_authorization_and_no_assignment_requests_void()
    {
        var t = RecoveredTrip(); // MATCHING round 1, no current assignment
        Assert.True(t.IsPaymentAuthorized);
        Assert.Null(t.AssignedDriverId);

        var outcome = t.CancelBeforeStart(At(6));

        Assert.True(outcome.Applied);
        Assert.Equal(TripState.Cancelled, t.State);
        Assert.Equal(TripCancellationReason.RiderCancelled, t.CancellationReason);
        Assert.True(outcome.Compensation.PaymentVoidNeeded);
        Assert.Equal(PayKey, outcome.Compensation.PaymentOperationKey);
        Assert.False(outcome.Compensation.DriverReleaseNeeded);
    }

    [Fact]
    public void MatchFailed_with_retained_authorization_and_no_assignment_rehydrates()
    {
        var created = new DateTime(2026, 10, 25, 8, 0, 0, DateTimeKind.Utc);
        var trip = Trip.Domain.Trip.Rehydrate(
            Guid.NewGuid(), "rider-w11-legacy", TripState.MatchFailed, 1, 7,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", created), created, created.AddMinutes(7),
            isPaymentAuthorized: true, paymentOperationKey: PayKey, rescueCount: 1);

        Assert.Equal(TripState.MatchFailed, trip.State);
        Assert.True(trip.IsPaymentAuthorized);
        Assert.Null(trip.AssignedDriverId);
        Assert.Null(trip.ReservationId);
        Assert.Equal(PayKey, trip.PaymentOperationKey);
    }
}
