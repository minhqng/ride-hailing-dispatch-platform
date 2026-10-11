namespace Trip.Domain;

// Smallest explicit domain contract for W05 cancellation compensation intent
// (docs/01 §6.8, §3.2; docs/05A §9 A-W05-05).
//
// Distinguishes three facts that must never be conflated:
//   1. Trip legal state transition (CANCELLED terminal) — decided here.
//   2. Driver release actually completed — NOT decided here; a later workflow
//      must call Driver authority with the exact (tripId, reservationId).
//   3. Payment refund/reversal actually completed — NOT decided here; a later
//      workflow must void the exact operationKey with Payment authority.
//
// W05 records the intent only. No Saga, no Outbox, no broker, no remote call.
// Later authorized workflow code consumes this intent.
public sealed record TripCompensationIntent(
    bool DriverReleaseNeeded,
    string? DriverId,
    Guid? ReservationId,
    bool PaymentVoidNeeded,
    string? PaymentOperationKey)
{
    public static TripCompensationIntent None { get; } = new(
        DriverReleaseNeeded: false,
        DriverId: null,
        ReservationId: null,
        PaymentVoidNeeded: false,
        PaymentOperationKey: null);
}

// Result of CancelBeforeStart: whether the Trip mutated plus the exact
// cleanup identity the caller must eventually reconcile. On replay (already
// CANCELLED) Applied is false and the intent re-describes the retained
// assignment so a retried cleanup remains fenced and safe.
public sealed record TripCancelOutcome(
    bool Applied,
    TripCompensationIntent Compensation);
