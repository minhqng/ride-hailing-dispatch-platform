namespace Trip.Domain;

// Persisted cause of a pre-start cancellation. The state remains CANCELLED;
// this value distinguishes a Rider-requested cancellation from the terminal
// Ride Rescue outcome required by docs/01 §6.9:
//   no replacement according to policy -> CANCELLED(RESCUE_NO_DRIVER).
public static class TripCancellationReason
{
    public const string RiderCancelled = "RIDER_CANCELLED";
    public const string RescueNoDriver = "RESCUE_NO_DRIVER";
    public const string AuthorizationFailedDuringRescue = "AUTH_FAILED_DURING_RESCUE";

    public static bool IsKnown(string value) =>
        value is RiderCancelled or RescueNoDriver or AuthorizationFailedDuringRescue;
}
