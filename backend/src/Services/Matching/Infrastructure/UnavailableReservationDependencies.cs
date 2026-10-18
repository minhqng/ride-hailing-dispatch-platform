using Matching.Application;

namespace Matching.Infrastructure;

public sealed class UnavailableDriverReservationAuthority : IDriverReservationAuthority
{
    public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult<ReservationQueryReply>(new ReservationQueryReply.DependencyUnavailable(
            "degraded:authenticated-driver-transport-unavailable"));
    }

    public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult<ReservationReserveReply>(new ReservationReserveReply.DependencyUnavailable(
            "degraded:authenticated-driver-transport-unavailable"));
    }
}

public sealed class UnavailableCandidateStartGate : ICandidateStartGate
{
    public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult(CandidateStartVerdict.NotPermitted);
    }
}
