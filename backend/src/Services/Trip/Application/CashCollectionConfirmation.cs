namespace Trip.Application;

// Shared server-side rules for the Driver cash-collected confirmation. The
// endpoint performs the durable write; the decision vocabulary and the
// idempotent timestamp live here so every path (and its tests) agrees.
public enum CashCollectionDecision
{
    NotFound,
    TripNotCompleted,
    CashNotApplicable,
    AlreadyCollected,
    Confirm,
}

public static class CashCollectionConfirmation
{
    public const string CashPendingCollection = "CASH_PENDING_COLLECTION";
    public const string CashCollected = "CASH_COLLECTED";

    // A foreign Driver is indistinguishable from a missing Trip (404), and a
    // prior confirmation is reported as an idempotent success, never rewritten.
    public static CashCollectionDecision Decide(
        bool tripExists,
        bool assignedToCaller,
        string? state,
        string? paymentMethod,
        DateTime? cashCollectedAt)
    {
        if (!tripExists || !assignedToCaller) return CashCollectionDecision.NotFound;
        if (!string.Equals(state, "COMPLETED", StringComparison.Ordinal))
            return CashCollectionDecision.TripNotCompleted;
        if (!string.Equals(paymentMethod, "CASH", StringComparison.Ordinal))
            return CashCollectionDecision.CashNotApplicable;
        return cashCollectedAt is null
            ? CashCollectionDecision.Confirm
            : CashCollectionDecision.AlreadyCollected;
    }

    // PostgreSQL stores microseconds. Truncating once at the write boundary
    // makes the applied timestamp identical to the value re-read on an
    // idempotent replay.
    public static DateTime ResolveCollectedAt(DateTime? existing, DateTime nowUtc)
    {
        if (existing is { } prior) return DateTime.SpecifyKind(prior, DateTimeKind.Utc);
        var ticks = nowUtc.Ticks - nowUtc.Ticks % TimeSpan.TicksPerMicrosecond;
        return new DateTime(ticks, DateTimeKind.Utc);
    }

    // Cash money truth before the Driver attests stays pending collection;
    // only a durable confirmation moves it to collected.
    public static string CashPaymentStatus(DateTime? cashCollectedAt) =>
        cashCollectedAt is null ? CashPendingCollection : CashCollected;
}
