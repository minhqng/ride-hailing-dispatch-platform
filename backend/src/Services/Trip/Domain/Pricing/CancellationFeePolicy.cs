namespace Trip.Domain.Pricing;

public enum CancellationActor
{
    Rider,
    Driver,
    System,
}

// Pure cancellation-fee policy. Trip has no persisted cancellation timestamp
// or driver-entered fee in this slice, so the policy is implemented and
// tested but deliberately NOT wired to the cancel endpoint. Future lifecycle
// work supplies the wait duration and actor; no current endpoint fabricates
// them.
public static class CancellationFeePolicy
{
    public static long CalculateFeeMinor(
        PricingPolicy policy,
        CancellationActor actor,
        TimeSpan waitedBeforeCancel,
        TimeSpan freeWait)
    {
        ArgumentNullException.ThrowIfNull(policy);
        if (actor != CancellationActor.Rider) return 0;
        if (waitedBeforeCancel <= freeWait) return 0;
        return policy.CancellationFeeMinor;
    }
}
