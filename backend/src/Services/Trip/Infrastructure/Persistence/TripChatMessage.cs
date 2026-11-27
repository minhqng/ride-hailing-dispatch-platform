using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// One persisted text message in a Trip-scoped chat. The server owns the id,
// sender identity/role and timestamp; the row is append-only. Trip deletion
// is restricted because the Trip keeps cleanup evidence after terminal states.
public sealed class TripChatMessage
{
    public Guid MessageId { get; private set; }

    public Guid TripId { get; private set; }

    public string SenderId { get; private set; } = string.Empty;

    // RIDER or DRIVER (canonical names owned by TripChatRoles).
    public string SenderRole { get; private set; } = string.Empty;

    public string Body { get; private set; } = string.Empty;

    // Optional sender-supplied correlation key for retry-safe sends. Unique
    // per (trip, sender) when present.
    public string? ClientMessageId { get; private set; }

    public DateTime CreatedAt { get; private set; }

    // EF Core materialization only.
    private TripChatMessage()
    {
    }

    internal static TripChatMessage Create(
        Guid tripId, string senderId, string senderRole, string body, DateTime createdAtUtc,
        string? clientMessageId = null)
    {
        if (tripId == Guid.Empty) throw new ArgumentException("TripId is required.", nameof(tripId));
        ArgumentException.ThrowIfNullOrWhiteSpace(senderId);
        if (!TripChatRoles.IsCanonical(senderRole))
            throw new ArgumentOutOfRangeException(nameof(senderRole), senderRole, "Unknown chat sender role.");
        if (!TripChatRules.TryNormalizeBody(body, out var normalizedBody))
            throw new ArgumentException("Chat body is invalid.", nameof(body));
        if (!TripChatRules.TryNormalizeClientMessageId(clientMessageId, out var normalizedClientMessageId))
            throw new ArgumentException("Chat client message id is invalid.", nameof(clientMessageId));

        return new TripChatMessage
        {
            MessageId = Guid.NewGuid(),
            TripId = tripId,
            SenderId = senderId,
            SenderRole = senderRole,
            Body = normalizedBody,
            ClientMessageId = normalizedClientMessageId,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}
