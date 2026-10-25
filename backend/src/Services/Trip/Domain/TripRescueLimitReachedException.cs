namespace Trip.Domain;

// P0 Ride Rescue policy rejection kept distinct from generic illegal-state
// rejection so the API can return a stable, non-retryable rescue-limit error
// instead of a generic conflict. No state changes when this is thrown.
public sealed class TripRescueLimitReachedException : InvalidOperationException
{
    public TripRescueLimitReachedException(Guid tripId, int rescueCount, int rescueLimit)
        : base($"Trip '{tripId}' already used {rescueCount} of {rescueLimit} allowed rescue cycles.")
    {
        TripId = tripId;
        RescueCount = rescueCount;
        RescueLimit = rescueLimit;
    }

    public Guid TripId { get; }

    public int RescueCount { get; }

    public int RescueLimit { get; }
}
