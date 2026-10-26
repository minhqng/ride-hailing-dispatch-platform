namespace RideHailing.Messaging;

/// <summary>Shared rule for every service-owned relay: only a positive confirm permits marking sent.</summary>
public static class OutboxDispatch
{
    public static async Task<bool> ConfirmAsync<T>(MessageEnvelopeV1<T> envelope,
        Func<MessageEnvelopeV1<T>, CancellationToken, Task<PublishOutcome>> publish,
        CancellationToken ct, FaultPointProvider? faults = null)
    {
        var outcome = await publish(envelope, ct);
        if (outcome != PublishOutcome.Confirmed) return false;
        if (faults is not null) await faults.HitAsync(FaultPointProvider.AfterConfirmBeforeMark, ct);
        return true;
    }
}
