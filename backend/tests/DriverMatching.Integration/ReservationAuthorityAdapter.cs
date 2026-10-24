extern alias DriverSvc;
extern alias MatchingSvc;

using System.Collections.Concurrent;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using Microsoft.EntityFrameworkCore;

namespace DriverMatching.Integration;

// Test-only mapping of the committed Driver application contract, with explicit
// response-loss/snapshot barriers. No production service references Driver.
internal sealed class ReservationAuthorityAdapter(DbContextOptions<DriverDbContext> options) : IDriverReservationAuthority
{
    public ReserveDriverService ReserveService { get; } = new(options, TimeProvider.System, new DeferredDriverReservationProjection());
    public QueryReservationOutcomeService QueryService { get; } = new(options);
    public ConcurrentQueue<ClaimedAttempt> Reserves { get; } = new();
    public ConcurrentQueue<ClaimedAttempt> Queries { get; } = new();
    public Func<ClaimedAttempt, CancellationToken, Task<ReservationReserveReply>>? ReserveHook { get; set; }
    public Func<ClaimedAttempt, CancellationToken, Task<ReservationQueryReply>>? QueryHook { get; set; }

    public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt id, CancellationToken ct)
    {
        Reserves.Enqueue(id);
        return ReserveHook is null ? ReserveRealAsync(id, ct) : ReserveHook(id, ct);
    }

    public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct)
    {
        Queries.Enqueue(id);
        return QueryHook is null ? QueryRealAsync(id, ct) : QueryHook(id, ct);
    }

    public async Task<ReservationReserveReply> ReserveRealAsync(ClaimedAttempt id, CancellationToken ct = default) =>
        await ReserveService.ReserveAsync(new(id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion,
            new DriverSvc::Driver.Messaging.DriverEventLineage(id.MatchingRound)), ct) switch
        {
            ReserveDriverOutcome.DefinitivelyRejected r => new ReservationReserveReply.DefinitivelyRejected(r.DriverId, r.TripId, r.ReservationId, r.ExpectedVersion, r.Reason),
            ReserveDriverOutcome.Reserved r => new ReservationReserveReply.Reserved(r.DriverId, r.TripId, r.ReservationId, r.Version),
            ReserveDriverOutcome.ReplaySuccess r => new ReservationReserveReply.ReplaySuccess(r.DriverId, r.TripId, r.ReservationId, r.Version),
            ReserveDriverOutcome.DifferentReservationConflict r => new ReservationReserveReply.DifferentReservationConflict(r.Reason),
            ReserveDriverOutcome.VersionConflict r => new ReservationReserveReply.VersionConflict(r.CurrentVersion),
            ReserveDriverOutcome.NotAvailable r => new ReservationReserveReply.NotAvailable(r.Reason),
            ReserveDriverOutcome.NotFound => new ReservationReserveReply.NotFound(),
            ReserveDriverOutcome.ValidationFailure r => new ReservationReserveReply.ValidationFailure(r.Reason),
            ReserveDriverOutcome.DependencyUnavailable r => new ReservationReserveReply.DependencyUnavailable(r.Reason),
            _ => throw new InvalidOperationException("Unmapped Driver reserve reply.")
        };

    public async Task<ReservationQueryReply> QueryRealAsync(ClaimedAttempt id, CancellationToken ct = default) =>
        await QueryService.QueryAsync(new(id.DriverId, id.TripId, id.ReservationId), ct) switch
        {
            QueryReservationOutcome.DefinitivelyRejected r => new ReservationQueryReply.DefinitivelyRejected(r.DriverId, r.TripId, r.ReservationId, r.ExpectedVersion, r.Reason),
            QueryReservationOutcome.CurrentlyOwned r => new ReservationQueryReply.CurrentlyOwned(r.DriverId, r.TripId, r.ReservationId, r.Version),
            QueryReservationOutcome.HistoricallyCompleted r => new ReservationQueryReply.HistoricallyCompleted(r.DriverId, r.TripId, r.ReservationId, r.CompletedAt),
            QueryReservationOutcome.HistoricallyReleased r => new ReservationQueryReply.HistoricallyReleased(r.DriverId, r.TripId, r.ReservationId, r.ReleasedAt),
            QueryReservationOutcome.CurrentlyOwnedByOther r => new ReservationQueryReply.CurrentlyOwnedByOther(r.DriverId, r.Status, r.CurrentReservationId, r.CurrentTripId),
            QueryReservationOutcome.NotObserved r => new ReservationQueryReply.NotObserved(r.DriverId, r.TripId, r.ReservationId),
            QueryReservationOutcome.ContradictoryIdentity r => new ReservationQueryReply.ContradictoryIdentity(r.Reason),
            QueryReservationOutcome.ValidationFailure r => new ReservationQueryReply.ValidationFailure(r.Reason),
            QueryReservationOutcome.DependencyUnavailable r => new ReservationQueryReply.DependencyUnavailable(r.Reason),
            _ => throw new InvalidOperationException("Unmapped Driver query reply.")
        };
}

internal sealed class TestCandidateStartGate : ICandidateStartGate
{
    public CandidateStartVerdict Verdict { get; set; } = CandidateStartVerdict.Permitted;
    public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult(Verdict);
    }
}
