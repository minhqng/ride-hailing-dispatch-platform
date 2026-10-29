using Matching.Application;
using RideHailing.Messaging;

namespace Matching.Messaging;

/// <summary>
/// Production consumer for ordinary Trip-created rounds. The message is only
/// an admission request: durable receipts and the per-Trip round row decide
/// whether it creates exactly one logical round.
/// </summary>
public sealed class MatchingOrdinaryIntakeHandler(RideRequestedIntakeService intake)
{
    public async Task HandleAsync(MessageEnvelopeV1<RideRequested> message, CancellationToken ct)
    {
        var payload = message.Payload;
        if (message.MessageType != "RideRequested" || payload is null)
            throw new MessageHandlingException(FailureClass.PermanentSchema);
        // This queue is the ordinary workflow for every round: round zero is
        // initial admission and round N is a canonical re-entry that must name
        // the released winner of round N-1. Replacement commands arrive on
        // matching.ride-requested and are consumed by the replacement worker.
        var outcome = await intake.AcceptAsync(message, ct);
        if (outcome.AckEligible) return;
        throw outcome.Kind switch
        {
            IntakeKind.Invalid => new MessageHandlingException(FailureClass.PermanentSchema, outcome.Reason),
            IntakeKind.Conflict => new MessageHandlingException(FailureClass.DomainConflict, outcome.Reason),
            _ => new MessageHandlingException(FailureClass.TransientDependency, outcome.Reason)
        };
    }
}

public sealed class MatchingOrdinaryHealth
{
    private int connected;
    public bool Connected => Volatile.Read(ref connected) == 1;
    public void MarkConnected() => Interlocked.Exchange(ref connected, 1);
    public void MarkDisconnected() => Interlocked.Exchange(ref connected, 0);
}
