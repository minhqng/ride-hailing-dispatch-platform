using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

internal static class TripCleanupStore
{
    // Call only inside the transaction locking the owning Trip row. An intent
    // is an obligation, never a release/void outcome; the deterministic Outbox
    // row carries the actual command and is backfilled for any pre-outbox
    // intent that is still outstanding.
    internal static async Task AddAsync(TripDbContext db, Guid tripId, string kind,
        string identity, string? driverId, int round, DateTime now, CancellationToken ct)
    {
        var existing = await db.CleanupIntents.FindAsync([tripId, kind, identity], ct);
        if (existing is not null)
        {
            if (existing.DriverId != driverId || existing.MatchingRound != round)
                throw new InvalidOperationException("Cleanup identity was reused with different lineage.");
            if (existing.ConfirmedAt is not null) return; // Conclusive obligations are never re-emitted.
        }
        var trip = db.Trips.Local.SingleOrDefault(x => x.TripId == tripId)
            ?? await db.Trips.SingleAsync(x => x.TripId == tripId, ct);
        var message = kind == "ReleaseReservation"
            ? TripOutboxMessage.Create(tripId, trip.Version, "ReleaseDriver", "release/" + identity,
                "driver.release", new { TripId = tripId, DriverId = driverId, ReservationId = Guid.Parse(identity), MatchingRound = round }, now,
                db.IntegrationCorrelationId, db.IntegrationCausationId)
            : TripOutboxMessage.Create(tripId, trip.Version, "VoidPayment", "void/" + identity,
                "payment.VoidPayment", new
                {
                    TripId = tripId,
                    OperationKey = Trip.Application.TripWorkflow.OperationKey(tripId, "void", round),
                    AmountMinor = trip.FareAmountMinor, Currency = trip.FareCurrency, AuthorizationOperationKey = identity
                }, now,
                db.IntegrationCorrelationId, db.IntegrationCausationId);
        if (existing is null)
        {
            db.CleanupIntents.Add(new TripCleanupIntent
            {
                TripId = tripId, Kind = kind, Identity = identity, DriverId = driverId,
                MatchingRound = round, CreatedAt = now
            });
        }
        // Backfill only when neither the change tracker nor the row holds it.
        if (db.Outbox.Local.Any(x => x.MessageId == message.MessageId)) return;
        if (await db.Outbox.AnyAsync(x => x.MessageId == message.MessageId, ct)) return;
        db.Outbox.Add(message);
    }
}
