using RideHailing.Messaging;
using Trip.Application;

namespace Trip.Tests.Domain;

public sealed class DriverOfferSweepTests
{
    private static readonly DateTime ReservedAt =
        new(2026, 11, 26, 10, 0, 0, DateTimeKind.Utc);

    private static DriverAssignmentState Assignment(
        Guid tripId, Guid reservationId, DateTime? reservedAt = null) =>
        new("driver-a", "RESERVED", 4, tripId, reservationId, 3, 1, "session-a",
            reservedAt ?? ReservedAt);

    [Fact]
    public void Due_only_at_or_after_the_shared_server_deadline()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var assignment = Assignment(tripId, reservationId);
        var policy = new DriverOfferPolicy(30);

        Assert.False(DriverOfferSweep.IsDue(assignment, tripId, "driver-a",
            reservationId, 3, policy, ReservedAt.AddSeconds(29.999)));
        Assert.True(DriverOfferSweep.IsDue(assignment, tripId, "driver-a",
            reservationId, 3, policy, ReservedAt.AddSeconds(30)));
        Assert.True(DriverOfferSweep.IsDue(assignment, tripId, "driver-a",
            reservationId, 3, policy, ReservedAt.AddSeconds(31)));
    }

    [Fact]
    public void Repeated_due_evaluation_is_stable_and_never_extends_the_window()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var assignment = Assignment(tripId, reservationId);
        var policy = new DriverOfferPolicy(30);
        var now = ReservedAt.AddSeconds(30);

        Assert.True(DriverOfferSweep.IsDue(assignment, tripId, "driver-a", reservationId, 3, policy, now));
        Assert.True(DriverOfferSweep.IsDue(assignment, tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(assignment, tripId, "driver-a",
            reservationId, 3, policy, ReservedAt.AddSeconds(29)));
    }

    [Fact]
    public void Foreign_stale_or_unusable_assignment_is_never_due()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        var policy = new DriverOfferPolicy(30);
        var now = ReservedAt.AddSeconds(60);

        Assert.False(DriverOfferSweep.IsDue(null, tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { Status = "BUSY" },
            tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { TripId = Guid.NewGuid() },
            tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { ReservationId = Guid.NewGuid() },
            tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { MatchingRound = 2 },
            tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { DriverId = "driver-b" },
            tripId, "driver-a", reservationId, 3, policy, now));
        Assert.False(DriverOfferSweep.IsDue(Assignment(tripId, reservationId) with { ReservedAt = null },
            tripId, "driver-a", reservationId, 3, policy, now));
    }

    [Fact]
    public void Conclusion_decision_is_idempotent_after_pre_acceptance_release()
    {
        var reservationId = Guid.NewGuid();

        Assert.Equal(DriverOfferRowDecision.Proceed, DriverOfferConclusion.Decide(
            "DRIVER_RESERVED", "driver-a", reservationId, 3, "driver-a", reservationId, 3));
        // First conclusion has already advanced to MATCHING(round + 1); every
        // later sweep/reject observes a safe no-op, not a second release.
        Assert.Equal(DriverOfferRowDecision.AlreadyResolved, DriverOfferConclusion.Decide(
            "MATCHING", null, null, 4, "driver-a", reservationId, 3));
        Assert.Equal(DriverOfferRowDecision.AlreadyResolved, DriverOfferConclusion.Decide(
            "MATCHING", null, null, 5, "driver-a", reservationId, 3));
    }

    [Fact]
    public void Conclusion_decision_rejects_foreign_or_stale_offer_identity()
    {
        var reservationId = Guid.NewGuid();

        Assert.Equal(DriverOfferRowDecision.Stale, DriverOfferConclusion.Decide(
            "DRIVER_RESERVED", "driver-b", reservationId, 3, "driver-a", reservationId, 3));
        Assert.Equal(DriverOfferRowDecision.Stale, DriverOfferConclusion.Decide(
            "DRIVER_RESERVED", "driver-a", Guid.NewGuid(), 3, "driver-a", reservationId, 3));
        Assert.Equal(DriverOfferRowDecision.Stale, DriverOfferConclusion.Decide(
            "DRIVER_RESERVED", "driver-a", reservationId, 2, "driver-a", reservationId, 3));
        Assert.Equal(DriverOfferRowDecision.Stale, DriverOfferConclusion.Decide(
            "DRIVER_ACCEPTED", "driver-a", reservationId, 3, "driver-a", reservationId, 3));
        Assert.Equal(DriverOfferRowDecision.Stale, DriverOfferConclusion.Decide(
            "MATCHING", null, null, 2, "driver-a", reservationId, 3));
    }
}
