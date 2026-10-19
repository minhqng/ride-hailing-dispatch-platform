extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Application;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class ReservationLoserLivenessTests(ReservationReconciliationFixture fixture)
{
    [Fact]
    public async Task OfflineWinner_ConclusivelyRejectsOriginalAttempt_ThenPermitsNextCandidate()
    {
        var ids = await fixture.SeedAsync();
        var id = ids[0];
        var offline = new GoOfflineService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
        Assert.IsType<GoOfflineOutcome.WentOffline>(await offline.GoOfflineAsync(new(id.DriverId, id.ObservedDriverVersion)));
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        var claims = new MatchingAttemptClaimService(fixture.MatchingOptions, TimeProvider.System);
        var execution = new MatchingReservationExecutionService(fixture.MatchingOptions, claims,
            authority, new TestCandidateStartGate(), TimeProvider.System);

        var result = await execution.StartAsync(id.TripId, id.MatchingRound, id.Ordinal);
        Assert.Equal(AttemptExecutionKind.Rejected, result.Kind);
        await using (var db = new MatchingDbContext(fixture.MatchingOptions))
        {
            var attempt = await db.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId && a.Ordinal == 0);
            Assert.Equal("REJECTED", attempt.Status);
            Assert.Equal(id.ReservationId, attempt.ReservationId);
        }
        var next = await execution.StartAsync(id.TripId, id.MatchingRound, 1);
        Assert.Equal(AttemptExecutionKind.Reserved, next.Kind);
        Assert.Equal(new[] { id, ids[1] }, authority.Reserves.ToArray());
        await using var driver = new DriverSvc::Driver.Infrastructure.Persistence.DriverDbContext(fixture.DriverOptions);
        Assert.False(await driver.ReservationHistory.AnyAsync(h => h.ReservationId == id.ReservationId));
        Assert.Equal(ids[1].ReservationId,
            (await driver.Drivers.SingleAsync(d => d.DriverId == ids[1].DriverId)).ReservationId);
    }
}
