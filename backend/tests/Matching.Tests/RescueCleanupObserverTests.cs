using Matching.Application;

namespace Matching.Tests;

public sealed class RescueCleanupObserverTests
{
    [Theory]
    [InlineData("released", true)]
    [InlineData("wrong-driver", false)]
    [InlineData("wrong-trip", false)]
    [InlineData("wrong-reservation", false)]
    [InlineData("no-timestamp", false)]
    [InlineData("current", false)]
    [InlineData("not-observed", false)]
    [InlineData("completed", false)]
    [InlineData("contradiction", false)]
    [InlineData("unavailable", false)]
    [InlineData("timeout", false)]
    public async Task OnlyExactHistoricalReleaseIsConclusive(string kind, bool conclusive)
    {
        var id = new ClaimedAttempt(Guid.NewGuid(), 4, 2, "old-driver", Guid.NewGuid(), 7);
        var at = new DateTime(2026, 10, 24, 0, 0, 0, DateTimeKind.Utc);
        ReservationQueryReply reply = kind switch
        {
            "current" => new ReservationQueryReply.CurrentlyOwned(id.DriverId, id.TripId, id.ReservationId, 8),
            "not-observed" => new ReservationQueryReply.NotObserved(id.DriverId, id.TripId, id.ReservationId),
            "completed" => new ReservationQueryReply.HistoricallyCompleted(id.DriverId, id.TripId, id.ReservationId, at),
            "contradiction" => new ReservationQueryReply.ContradictoryIdentity("exact-history-conflict"),
            "unavailable" => new ReservationQueryReply.DependencyUnavailable("unavailable"),
            _ => new ReservationQueryReply.HistoricallyReleased(kind == "wrong-driver" ? "other-driver" : id.DriverId,
                kind == "wrong-trip" ? Guid.NewGuid() : id.TripId,
                kind == "wrong-reservation" ? Guid.NewGuid() : id.ReservationId,
                kind == "no-timestamp" ? default : at)
        };
        var authority = new QueryAuthority(id, reply, kind == "timeout");
        var result = await new RescueCleanupObserver(authority).ObserveAsync(id);
        Assert.Equal(conclusive, result is not null);
        if (conclusive) Assert.Equal(new ExactReleaseObservation(id, at), result);
        Assert.Equal(1, authority.Queries);
    }

    [Fact]
    public async Task CallerCancellationPropagatesWithoutCleanupProof()
    {
        var id = new ClaimedAttempt(Guid.NewGuid(), 4, 0, "driver", Guid.NewGuid(), 7);
        using var cancelled = new CancellationTokenSource();
        cancelled.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => new RescueCleanupObserver(
            new QueryAuthority(id, new ReservationQueryReply.NotObserved(id.DriverId, id.TripId, id.ReservationId)))
            .ObserveAsync(id, cancelled.Token));
    }

    private sealed class QueryAuthority(ClaimedAttempt expected, ReservationQueryReply reply, bool timeout = false) : IDriverReservationAuthority
    {
        internal int Queries;
        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt id, CancellationToken ct)
        {
            Assert.Equal(expected, id);
            ct.ThrowIfCancellationRequested();
            Queries++;
            if (timeout) throw new TimeoutException("controlled transport loss");
            return Task.FromResult(reply);
        }
        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct) =>
            throw new InvalidOperationException("Cleanup observation cannot reserve.");
    }
}
