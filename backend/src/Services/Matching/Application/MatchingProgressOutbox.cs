using System.Text.Json;
using Matching.Infrastructure.Persistence;
using RideHailing.Messaging;

namespace Matching.Application;

/// <summary>
/// Matching-owned progress facts. A row is added inside the same transaction
/// as the durable stage/round mutation it describes; publication remains the
/// production outbox relay's responsibility.
/// </summary>
public static class MatchingProgressOutbox
{
    public static void Enqueue(MatchingDbContext db, Guid tripId, int round, int stageNo, string status,
        long workflowVersion, DateTime now, string correlationId, string causationId)
    {
        if (stageNo is < 0 or > 2) throw new ArgumentOutOfRangeException(nameof(stageNo));
        if (status is not ("OPEN" or "EXHAUSTED" or "UNKNOWN" or "RESERVED"))
            throw new ArgumentOutOfRangeException(nameof(status));
        if (workflowVersion < 1) throw new ArgumentOutOfRangeException(nameof(workflowVersion));

        // Persist the same microsecond instant the relay compares back to the
        // stored envelope; PostgreSQL timestamps do not retain 100ns ticks.
        now = new DateTime(now.Ticks - now.Ticks % 10, DateTimeKind.Utc);
        var messageId = Guid.NewGuid();
        var payload = new MatchingProgressed(tripId, round, $"S{stageNo}", status, workflowVersion);
        var envelope = new MessageEnvelopeV1<MatchingProgressed>(messageId, "MatchingProgressed", 1, now,
            correlationId, causationId, tripId.ToString("D"), workflowVersion, payload);
        db.MatchingOutbox.Add(new MatchingOutboxRecord
        {
            MessageId = messageId,
            TripId = tripId,
            MatchingRound = round,
            MessageType = "MatchingProgressed",
            EnvelopeJson = JsonSerializer.Serialize(envelope),
            CreatedAt = now
        });
    }
}
