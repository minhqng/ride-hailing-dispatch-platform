using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// A-owned wire contract for the ordinary matching candidate-start precheck.
// Matching asks this before claiming an attempt; it is a bounded permission
// observation, not a distributed lock. Trip still owns the assignment fence
// and treats a reservation that arrives after cancellation as exact cleanup.
public sealed record TripCandidateStartRequest(Guid TripId, int MatchingRound);
public sealed record TripCandidateStartDecision(bool Permitted, string? Reason, bool Retryable = false,
    Guid TripId = default, int MatchingRound = -1);

public sealed class TripCandidateStartAuthorityService(DbContextOptions<TripDbContext> options)
{
    public async Task<TripCandidateStartDecision> CheckAsync(TripCandidateStartRequest request, CancellationToken ct)
    {
        if (request.TripId == Guid.Empty || request.MatchingRound < 0)
            return Denied(request, "invalid-candidate-start-request");

        await using var db = new TripDbContext(options);
        var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == request.TripId, ct);
        if (row is null) return Denied(request, "trip-not-found");
        var trip = TripMapper.ToDomain(row);

        if (trip.MatchingRound != request.MatchingRound) return Denied(request, "stale-matching-round");
        if (trip.State != TripState.Matching) return Denied(request, "trip-not-matching");
        if (trip.AssignedDriverId is not null || trip.ReservationId is not null)
            return Denied(request, "trip-already-assigned");

        // Ordinary rounds advance only from Trip's own conclusive pre-acceptance
        // release; the live Trip row above is their authority. Rescue-origin
        // rounds additionally require the exact non-revoked replacement
        // admission that opened them.
        if (request.MatchingRound > 0 && trip.RescueCount > 0)
        {
            var admission = await db.ReplacementAdmissions.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == request.TripId, ct);
            if (admission is null) return Denied(request, "replacement-not-admitted");
            if (admission.RevokedAt is not null) return Denied(request, "replacement-revoked");
            if (admission.NewMatchingRound != request.MatchingRound)
                return Denied(request, "replacement-round-mismatch");
        }

        return new(true, null, TripId: request.TripId, MatchingRound: request.MatchingRound);
    }

    private static TripCandidateStartDecision Denied(TripCandidateStartRequest request, string reason) =>
        new(false, reason, TripId: request.TripId, MatchingRound: request.MatchingRound);
}
