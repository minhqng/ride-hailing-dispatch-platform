using System.Text.Json;
using Driver.Infrastructure.Persistence;
using RideHailing.Messaging;

namespace Driver.Messaging;

// Reuses B's existing lease/eligibility/settlement protocol. This relay is
// limited to facts understood by the canonical Trip consumer.
public sealed class DriverFactRelay(DriverOutboxStore store)
{
    private static readonly IReadOnlySet<string> Approved = new HashSet<string>(StringComparer.Ordinal)
        { "DriverReserved", "DriverAccepted", "DriverReservationReleased" };
    private readonly string worker = "trip-facts-" + Guid.NewGuid().ToString("N");
    private Guid? cursor;

    public async Task<bool> DispatchOneAsync(Func<string, string, MessageEnvelopeV1<JsonElement>, CancellationToken, Task<PublishOutcome>> publish, CancellationToken ct)
    {
        var page = await store.ClaimEligibleAsync(worker, 64, cursor, Approved, ct);
        cursor = page.Cursor;
        if (page.Claim is not { } row) return false;
        var envelope = DriverRelayEligibility.Read(row, Approved)!;
        var key = row.MessageType switch { "DriverReserved" => "driver.reserved", "DriverAccepted" => "driver.accepted", _ => "driver.reservation.released" };
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(TimeSpan.FromSeconds(5));
        PublishOutcome result;
        try { result = await publish(RabbitTopologyV1.EventsExchange, key, envelope, deadline.Token); }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { result = PublishOutcome.Unknown; }
        // Unknown retains the lease. Restart republishes the stored MessageId.
        if (result != PublishOutcome.Unknown && !ct.IsCancellationRequested)
            await store.SettleAsync(row.MessageId, worker, row.LeaseToken!.Value, result,
                result == PublishOutcome.Confirmed ? null : "broker-unconfirmed", ct);
        return true;
    }
}
