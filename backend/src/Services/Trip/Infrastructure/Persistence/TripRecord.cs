namespace Trip.Infrastructure.Persistence;

// W3 mechanical persistence record for one logical ride lifecycle.
//
// This is NOT the W4 Trip aggregate: it carries identity + a canonical state
// marker and performs no transition validation. W4 will introduce the domain
// aggregate (transition methods, FareSnapshot, idempotency) and may add
// columns via additive migrations; this row shape must survive that.
//
// Deliberately deferred to W4+: fare snapshot, assignment reference
// (assigned driver / reservation), pickup verification, saga/outbox rows.
// See docs/01 §3.2 for the full conceptual aggregate this row will grow into.
public sealed class TripRecord
{
    public Guid TripId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    // Canonical Trip state marker (e.g. MATCHING). Stored as text; the legal
    // transition vocabulary belongs to the W4 domain aggregate, so W3 applies
    // no CHECK constraint that would freeze that vocabulary prematurely.
    public string State { get; private set; } = string.Empty;

    public int MatchingRound { get; private set; }

    // Optimistic-concurrency token for future guarded mutations
    // (docs/02 §12.3). W4 owns increment discipline.
    public long Version { get; private set; }

    public DateTime CreatedAt { get; private set; }

    public DateTime UpdatedAt { get; private set; }

    // EF Core materialization only.
    private TripRecord()
    {
    }

    public static TripRecord Create(Guid tripId, string riderId, string state, DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(state);

        return new TripRecord
        {
            TripId = tripId,
            RiderId = riderId,
            State = state,
            MatchingRound = 0,
            Version = 0,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
            UpdatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}
