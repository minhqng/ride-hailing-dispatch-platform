using System.Text.Json;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Driver.Infrastructure.Persistence;

public static class DriverOutboxWriter
{
    public static async Task WriteAsync(DriverDbContext db, string driverId, int version,
        string messageType, DateTime occurredAt, DriverEventLineage? lineage = null,
        Guid? tripId = null, Guid? reservationId = null, string? releaseReason = null,
        CancellationToken ct = default, Guid? operationId = null)
    {
        if (db.Database.CurrentTransaction is null)
            throw new InvalidOperationException("Driver intent requires the authoritative transaction.");
        var messageId = Guid.NewGuid();
        // The shared envelope requires correlation for publication. Legacy absence stays
        // null in storage and intentionally fails its production validation gate.
        var envelope = new MessageEnvelopeV1<DriverTransitionPayload>(messageId, messageType, 1,
            new DateTimeOffset(occurredAt), lineage?.CorrelationId!, lineage?.CausationId,
            driverId, version, new(driverId, tripId, reservationId, lineage?.MatchingRound, releaseReason, operationId));
        db.Outbox.Add(new DriverOutboxRecord
        {
            MessageId = messageId, DriverId = driverId, AggregateVersion = version,
            MessageType = messageType, EnvelopeJson = JsonSerializer.Serialize(envelope),
            OccurredAt = occurredAt, CorrelationId = lineage?.CorrelationId,
            CausationId = lineage?.CausationId, TripId = tripId, ReservationId = reservationId,
            MatchingRound = lineage?.MatchingRound,
        });
        await db.SaveChangesAsync(ct);
    }
}
