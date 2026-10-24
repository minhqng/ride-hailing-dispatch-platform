extern alias MatchingSvc;

using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using RideHailing.Messaging;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class ReplacementIngressFenceTests(ReservationReconciliationFixture fixture)
{
    [Fact]
    public async Task OrdinaryInputCannotOpenReplacementWithoutTripPermission()
    {
        var trip = Guid.NewGuid();
        var service = new RideRequestedIntakeService(fixture.MatchingOptions,
            ProgressiveMatchingPolicy.Default, TimeProvider.System);
        MessageEnvelopeV1<RideRequested> Input(int round, long version) => new(
            Guid.NewGuid(), "RideRequested", 1, DateTimeOffset.UtcNow,
            "rescue-ingress-test", "trip-authority-operation", trip.ToString(), version,
            new(trip, round, 10.762, 106.682));
        var original = Input(0, 10);
        Assert.True((await service.AcceptAsync(original)).AckEligible);
        Assert.False((await service.AcceptAsync(Input(1, 11))).AckEligible);
        Assert.True((await service.AcceptAsync(original)).AckEligible);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(1, await db.MatchingRounds.CountAsync(r => r.TripId == trip));
        Assert.Equal(1, await db.MatchingInputs.CountAsync(r => r.TripId == trip));
        Assert.Equal(1, await db.MatchingReceipts.CountAsync(r => r.TripId == trip));
    }

    [Fact]
    public async Task ConcurrentDifferentRoundsCannotBothPassInitialAdmission()
    {
        var trip = Guid.NewGuid();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(25));
        var barrier = new BothSavedBarrier();
        var options = new DbContextOptionsBuilder<MatchingDbContext>(fixture.MatchingOptions)
            .AddInterceptors(barrier).Options;
        var service = new RideRequestedIntakeService(options, ProgressiveMatchingPolicy.Default, TimeProvider.System);
        MessageEnvelopeV1<RideRequested> Input(int round) => new(Guid.NewGuid(), "RideRequested", 1,
            DateTimeOffset.UtcNow, "rescue-concurrent-test", "initial-input", trip.ToString(), 10 + round,
            new(trip, round, 10.762, 106.682));
        var pending = new[] { service.AcceptAsync(Input(0), deadline.Token), service.AcceptAsync(Input(1), deadline.Token) };
        IntakeOutcome[] outcomes;
        try
        {
            await barrier.BothEntered.Task.WaitAsync(deadline.Token);
            barrier.Resume.TrySetResult();
            outcomes = await Task.WhenAll(pending).WaitAsync(deadline.Token);
        }
        finally
        {
            barrier.Resume.TrySetResult();
            deadline.Cancel();
            try { await Task.WhenAll(pending); }
            catch (OperationCanceledException) when (deadline.IsCancellationRequested) { }
        }
        Assert.Single(outcomes, o => o.AckEligible);
        Assert.Single(outcomes, o => !o.AckEligible);
        await using var db = new MatchingDbContext(fixture.MatchingOptions);
        Assert.Equal(1, await db.MatchingRounds.CountAsync(r => r.TripId == trip));
        Assert.Equal(1, await db.MatchingInputs.CountAsync(r => r.TripId == trip));
        Assert.Equal(1, await db.MatchingReceipts.CountAsync(r => r.TripId == trip));
    }

    private sealed class BothSavedBarrier : SaveChangesInterceptor
    {
        private int entered;
        internal TaskCompletionSource BothEntered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData eventData, int result,
            CancellationToken cancellationToken = default)
        {
            if (Interlocked.Increment(ref entered) == 2) BothEntered.TrySetResult();
            await Resume.Task.WaitAsync(TimeSpan.FromSeconds(20), cancellationToken);
            return result;
        }
    }
}
