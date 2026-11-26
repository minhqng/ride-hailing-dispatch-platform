extern alias DriverSvc;
extern alias MatchingSvc;

using System.Diagnostics;
using System.Diagnostics.Metrics;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class TelemetryFailureTests(ReservationReconciliationFixture fixture)
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Observer_faults_preserve_remote_commit_identity_and_matching_finalization(bool loseReply)
    {
        var id = (await fixture.SeedAsync())[0];
        using var meter = new MeterListener();
        meter.InstrumentPublished = (instrument, owner) =>
        {
            if (instrument.Meter.Name is "RideHailing.Driver" or "RideHailing.Matching")
                owner.EnableMeasurementEvents(instrument);
        };
        meter.SetMeasurementEventCallback<long>((i, v, t, s) => throw new InvalidOperationException("test-observer"));
        meter.Start();
        using var activity = new ActivityListener
        {
            ShouldListenTo = source => source.Name is "RideHailing.Driver" or "RideHailing.Matching",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllData,
            ActivityStopped = _ => throw new InvalidOperationException("test-stop-observer")
        };
        ActivitySource.AddActivityListener(activity);
        var authority = new ReservationAuthorityAdapter(fixture.DriverOptions);
        if (loseReply)
            authority.ReserveHook = async (sent, ct) =>
            {
                await authority.ReserveRealAsync(sent, ct);
                return new ReservationReserveReply.DependencyUnavailable("suppressed-response-after-commit");
            };
        var service = new MatchingReservationExecutionService(fixture.MatchingOptions,
            new MatchingAttemptClaimService(fixture.MatchingOptions, TimeProvider.System), authority,
            new TestCandidateStartGate(), TimeProvider.System);
        var started = await service.StartAsync(id.TripId, id.MatchingRound, id.Ordinal);
        Assert.Equal(loseReply ? AttemptExecutionKind.DependencyUnavailable : AttemptExecutionKind.Reserved, started.Kind);
        if (loseReply)
            Assert.Equal(AttemptExecutionKind.Reserved,
                (await service.ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal)).Kind);
        await using var matching = new MatchingDbContext(fixture.MatchingOptions);
        var attempt = await matching.MatchingAttempts.SingleAsync(a => a.TripId == id.TripId && a.Ordinal == id.Ordinal);
        Assert.Equal("RESERVED", attempt.Status);
        Assert.Equal(id.ReservationId, attempt.ReservationId);
        await using var driver = new DriverDbContext(fixture.DriverOptions);
        var current = await driver.Drivers.SingleAsync(d => d.DriverId == id.DriverId);
        Assert.Equal(id.ReservationId, current.ReservationId);
        Assert.Equal(id.TripId, current.ReservedTripId);
        Assert.Equal(1, await driver.ReservationHistory.CountAsync(h => h.DriverId == id.DriverId));
        Assert.Single(authority.Reserves);
    }
}
