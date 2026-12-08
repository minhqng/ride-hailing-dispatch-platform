using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Application;

// Application-level proofs for the cash-collected confirmation rules. The
// endpoint's durable write uses these same helpers, so the decision
// vocabulary, idempotent timestamp and receipt status are exercised without
// requiring a database container.
public sealed class CashCollectionConfirmationTests
{
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0, DateTimeKind.Utc);

    private static CashCollectionDecision Decide(
        bool tripExists = true,
        bool assigned = true,
        string? state = "COMPLETED",
        string? paymentMethod = "CASH",
        DateTime? collectedAt = null) =>
        CashCollectionConfirmation.Decide(
            tripExists, assigned, state, paymentMethod, collectedAt);

    [Fact]
    public void Foreign_driver_is_indistinguishable_from_a_missing_trip()
    {
        Assert.Equal(CashCollectionDecision.NotFound, Decide(assigned: false));
        Assert.Equal(CashCollectionDecision.NotFound, Decide(tripExists: false));
    }

    [Fact]
    public void Non_cash_completed_trip_is_not_applicable()
    {
        Assert.Equal(CashCollectionDecision.CashNotApplicable,
            Decide(paymentMethod: "CARD"));
    }

    [Fact]
    public void Trip_before_completion_is_not_completed()
    {
        Assert.Equal(CashCollectionDecision.TripNotCompleted,
            Decide(state: "IN_PROGRESS"));
    }

    [Fact]
    public void Second_confirmation_is_idempotent_and_keeps_the_first_timestamp()
    {
        var first = CashCollectionConfirmation.ResolveCollectedAt(
            null, Now.AddTicks(TimeSpan.TicksPerMicrosecond - 1));

        Assert.Equal(CashCollectionDecision.Confirm, Decide());
        Assert.Equal(CashCollectionDecision.AlreadyCollected, Decide(collectedAt: first));

        var replay = CashCollectionConfirmation.ResolveCollectedAt(
            first, Now.AddMinutes(30));
        Assert.Equal(first, replay);
        Assert.Equal(DateTimeKind.Utc, replay.Kind);
        Assert.Equal(0, first.Ticks % TimeSpan.TicksPerMicrosecond);
    }

    [Fact]
    public void Receipt_status_moves_from_pending_to_collected_only_after_confirmation()
    {
        Assert.Equal("CASH_PENDING_COLLECTION",
            CashCollectionConfirmation.CashPaymentStatus(null));

        var confirmedAt = CashCollectionConfirmation.ResolveCollectedAt(null, Now);
        Assert.Equal("CASH_COLLECTED",
            CashCollectionConfirmation.CashPaymentStatus(confirmedAt));
    }

    [Fact]
    public void First_attestation_is_immutable_on_the_trip_row()
    {
        var record = TripRecord.Create(Guid.NewGuid(), "rider-1", "COMPLETED", Now);

        record.MarkCashCollected("driver-1", Now);
        record.MarkCashCollected("driver-2", Now.AddMinutes(1));

        Assert.Equal(Now, record.CashCollectedAt);
        Assert.Equal("driver-1", record.CashCollectedBy);
    }
}
