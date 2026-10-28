using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

internal static class TripCleanupStore
{
    // Call only inside the transaction locking the owning Trip row. An intent
    // is an obligation, never a release/void outcome. ReleaseReservation is
    // executed by TripCleanupExecutor through the guarded Driver HTTP
    // authority; there is no RabbitMQ release consumer. VoidPayment remains a
    // routable Outbox command to Payment. The deterministic command row is
    // backfilled for any pre-Outbox intent that is still outstanding.
    internal static async Task AddAsync(TripDbContext db, Guid tripId, string kind,
        string identity, string? driverId, int round, DateTime now, CancellationToken ct)
    {
        if (kind is not ("ReleaseReservation" or "VoidAuthorization"))
            throw new ArgumentOutOfRangeException(nameof(kind), kind, "Unknown cleanup obligation kind.");

        var existing = await db.CleanupIntents.FindAsync([tripId, kind, identity], ct);
        if (existing is not null)
        {
            if (existing.DriverId != driverId || existing.MatchingRound != round)
                throw new InvalidOperationException("Cleanup identity was reused with different lineage.");
            if (existing.ConfirmedAt is not null) return; // Conclusive obligations are never re-emitted.
        }
        var trip = db.Trips.Local.SingleOrDefault(x => x.TripId == tripId)
            ?? await db.Trips.SingleAsync(x => x.TripId == tripId, ct);
        if (existing is null)
        {
            db.CleanupIntents.Add(new TripCleanupIntent
            {
                TripId = tripId, Kind = kind, Identity = identity, DriverId = driverId,
                MatchingRound = round, CreatedAt = now
            });
        }

        if (kind != "VoidAuthorization") return;

        var message = TripOutboxMessage.Create(tripId, trip.Version, "VoidPayment", "void/" + identity,
            "payment.VoidPayment", new { TripId = tripId, OperationKey = Trip.Application.TripWorkflow.VoidOperationKey(identity),
                AmountMinor = trip.FareAmountMinor, Currency = trip.FareCurrency, AuthorizationOperationKey = identity }, now,
            db.IntegrationCorrelationId, db.IntegrationCausationId);
        // Backfill only when neither the change tracker nor the row holds it.
        if (db.Outbox.Local.Any(x => x.MessageId == message.MessageId)) return;
        if (await db.Outbox.AnyAsync(x => x.MessageId == message.MessageId, ct)) return;
        db.Outbox.Add(message);
    }
}
