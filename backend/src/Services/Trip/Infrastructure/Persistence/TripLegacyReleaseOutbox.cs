using System.Text.Json;
using Microsoft.EntityFrameworkCore;

namespace Trip.Infrastructure.Persistence;

// Compatibility policy for rows produced by the retired unroutable release
// command (DEC-W10-DRIVER-RELEASE). The guarded Driver HTTP authority is the
// only release executor. A legacy row is never published, deleted or marked
// PUBLISHED:
// - RETIRED: the exact durable ReleaseReservation intent exists, so the
//   cleanup obligation is independently retained by trip_cleanup_intents.
// - QUARANTINED: no matching intent (corrupt/foreign lineage); the row stays
//   visible for operator reconciliation and is not retried.
internal static class TripLegacyReleaseOutbox
{
    internal const string MessageType = "ReleaseDriver";
    internal const string RoutingKey = "driver.release";
    internal const string RetiredStatus = "RETIRED";
    internal const string QuarantinedStatus = "QUARANTINED";
    internal const string RetiredReason = "OBSOLETE_RELEASE_RETIRED_INTENT_RETAINED";
    internal const string UnmatchedReason = "OBSOLETE_RELEASE_NO_MATCHING_INTENT";
    internal const string InvalidReason = "OBSOLETE_RELEASE_INVALID_LINEAGE";

    internal static bool IsObsolete(TripOutboxMessage row) =>
        row.MessageType == MessageType && row.RoutingKey == RoutingKey;

    internal static async Task ApplyAsync(TripDbContext db, TripOutboxMessage row, DateTime now,
        CancellationToken ct)
    {
        if (!TryReadLineage(row, out var driverId, out var reservationId, out var matchingRound))
        {
            Quarantine(row, InvalidReason, now);
            return;
        }

        var intent = await db.CleanupIntents.AsNoTracking().SingleOrDefaultAsync(x =>
            x.TripId == row.AggregateId && x.Kind == "ReleaseReservation" &&
            x.Identity == reservationId.ToString("D"), ct);
        if (intent is null || intent.DriverId != driverId || intent.MatchingRound != matchingRound)
        {
            Quarantine(row, UnmatchedReason, now);
            return;
        }

        row.Status = RetiredStatus;
        row.LastError = RetiredReason;
        row.NextAttemptAt = now;
    }

    private static void Quarantine(TripOutboxMessage row, string reason, DateTime now)
    {
        row.Status = QuarantinedStatus;
        row.LastError = reason;
        row.NextAttemptAt = now;
    }

    private static bool TryReadLineage(TripOutboxMessage row, out string driverId,
        out Guid reservationId, out int matchingRound)
    {
        driverId = "";
        reservationId = Guid.Empty;
        matchingRound = 0;
        try
        {
            using var document = JsonDocument.Parse(row.Payload);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object ||
                !root.TryGetProperty("tripId", out var trip) || !trip.TryGetGuid(out var tripId) ||
                tripId != row.AggregateId ||
                !root.TryGetProperty("driverId", out var driver) || driver.ValueKind != JsonValueKind.String ||
                !root.TryGetProperty("reservationId", out var reservation) || !reservation.TryGetGuid(out reservationId) ||
                reservationId == Guid.Empty ||
                !root.TryGetProperty("matchingRound", out var round) || !round.TryGetInt32(out matchingRound) ||
                matchingRound < 0)
                return false;
            var candidate = driver.GetString();
            if (string.IsNullOrWhiteSpace(candidate)) return false;
            driverId = candidate;
            return true;
        }
        catch (JsonException)
        {
            return false;
        }
    }
}
