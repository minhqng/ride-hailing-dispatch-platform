namespace Trip.Infrastructure.Persistence;

// Durable CreateRide idempotency identity, Trip-owned (trip_db only).
// One row represents one committed logical CreateRide result:
//
//   (rider_id, idempotency_key) — mechanical uniqueness identity
//   request_fingerprint         — SHA-256 of canonical pickup/dropoff
//   trip_id                     — canonical Trip result (no FK by design: the
//                                 claim and the Trip commit atomically in one
//                                 transaction, so a conventional FK would only
//                                 force an artificial insert order without
//                                 adding safety; atomicity + replay tests prove
//                                 claim<->Trip coherence)
//   created_at                  — claim commit time (UTC)
//
// No PROCESSING workflow state, retry counters, broker fields or Saga
// metadata: a committed row always represents a committed logical result.
public sealed class RideCreateKey
{
    public string RiderId { get; private set; } = string.Empty;

    public string IdempotencyKey { get; private set; } = string.Empty;

    public string RequestFingerprint { get; private set; } = string.Empty;

    public Guid TripId { get; private set; }

    public DateTime CreatedAt { get; private set; }

    // EF Core materialization only.
    private RideCreateKey()
    {
    }

    public RideCreateKey(string riderId, string idempotencyKey, string requestFingerprint, Guid tripId, DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(idempotencyKey);
        ArgumentException.ThrowIfNullOrWhiteSpace(requestFingerprint);
        if (tripId == Guid.Empty)
        {
            throw new ArgumentException("Trip id must not be empty.", nameof(tripId));
        }

        RiderId = riderId;
        IdempotencyKey = idempotencyKey;
        RequestFingerprint = requestFingerprint;
        TripId = tripId;
        CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc);
    }
}
