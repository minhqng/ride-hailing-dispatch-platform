namespace Trip.Infrastructure.Persistence;

// Per-participant read cursor for a Trip-scoped chat. The cursor is monotonic:
// it only advances to a later (created_at, id) message on the same Trip.
// Participant identity is always derived from the authenticated principal.
public sealed class TripChatRead
{
    public Guid TripId { get; private set; }

    // RIDER or DRIVER (canonical names owned by TripChatRoles).
    public string ParticipantRole { get; private set; } = string.Empty;

    public string ParticipantId { get; private set; } = string.Empty;

    public Guid LastReadMessageId { get; private set; }

    public DateTime LastReadAt { get; private set; }

    // EF Core materialization only.
    private TripChatRead()
    {
    }
}
