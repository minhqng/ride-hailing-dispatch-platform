extern alias DriverSvc;
extern alias MatchingSvc;

using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using MatchingSvc::Matching.Application;
using MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace DriverMatching.Integration;

[Collection(ReservationReconciliationCollection.Name)]
public sealed class ReservationRejectionTests(ReservationReconciliationFixture fixture)
{
    private ReservationAuthorityAdapter Authority() => new(fixture.DriverOptions);
    private MatchingAttemptClaimService Claims => new(fixture.MatchingOptions, TimeProvider.System);
    private MatchingReservationExecutionService Execution(ReservationAuthorityAdapter authority) =>
        new(fixture.MatchingOptions, Claims, authority, new TestCandidateStartGate(), TimeProvider.System);

    private async Task<int> CountAsync(string table, Guid reservation)
    {
        await using var db = new DriverDbContext(fixture.DriverOptions);
        await db.Database.OpenConnectionAsync();
        await using var command = db.Database.GetDbConnection().CreateCommand();
        // Only fixed test-owned table names are passed by the tests below.
        command.CommandText = $"SELECT count(*) FROM {table} WHERE reservation_id = @reservation";
        var parameter = command.CreateParameter();
        parameter.ParameterName = "reservation";
        parameter.Value = reservation;
        command.Parameters.Add(parameter);
        return checked((int)(long)(await command.ExecuteScalarAsync())!);
    }

    private async Task OfflineAsync(ClaimedAttempt id)
    {
        var service = new GoOfflineService(fixture.DriverOptions, TimeProvider.System, new DeferredDriverReservationProjection());
        Assert.IsType<GoOfflineOutcome.WentOffline>(await service.GoOfflineAsync(new(id.DriverId, id.ObservedDriverVersion)));
    }

    [Fact]
    public async Task RejectionBeforeDelayedOriginal_PermanentlyFencesMissingDriverEvenAfterEnrollment()
    {
        var id = (await fixture.SeedAsync())[0];
        await using (var db = new DriverDbContext(fixture.DriverOptions))
            await db.Database.ExecuteSqlInterpolatedAsync($"DELETE FROM drivers WHERE driver_id = {id.DriverId}");

        var releaseOriginal = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var original = Task.Run(async () =>
        {
            await releaseOriginal.Task;
            return await Authority().ReserveRealAsync(id);
        });
        var rejected = Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(await Authority().ReserveRealAsync(id));
        Assert.Equal("not-found", rejected.Reason);
        await using (var db = new DriverDbContext(fixture.DriverOptions))
        {
            db.Drivers.Add(DriverRecord.Available(id.DriverId, id.ObservedDriverVersion, DateTime.UtcNow));
            await db.SaveChangesAsync();
        }
        releaseOriginal.SetResult();
        Assert.Equal(rejected, await original);
        Assert.Equal(1, await CountAsync("driver_reservation_decisions", id.ReservationId));
        Assert.Equal(0, await CountAsync("driver_reservation_history", id.ReservationId));
        await using var final = new DriverDbContext(fixture.DriverOptions);
        var row = await final.Drivers.SingleAsync(d => d.DriverId == id.DriverId);
        Assert.Equal("AVAILABLE", row.Status);
        Assert.Equal(id.ObservedDriverVersion, row.Version);
    }

    [Fact]
    public async Task LostRejectionReply_RecreatedServicesReadDurableProof_BeforeNextCandidate()
    {
        var ids = await fixture.SeedAsync();
        var id = ids[0];
        await OfflineAsync(id);
        var authority = Authority();
        authority.ReserveHook = async (sent, ct) =>
        {
            Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(await authority.ReserveRealAsync(sent, ct));
            throw new TimeoutException("test-only loss after durable rejection");
        };
        var result = await Execution(authority).StartAsync(id.TripId, id.MatchingRound, id.Ordinal);
        Assert.Equal(AttemptExecutionKind.Unresolved, result.Kind);
        Assert.Equal("UNKNOWN", result.DurableStatus);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(
            await Claims.TryClaimAsync(id.TripId, id.MatchingRound, 1));

        var restartedAuthority = Authority();
        var recovered = await Execution(restartedAuthority).ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal);
        Assert.Equal(AttemptExecutionKind.Rejected, recovered.Kind);
        Assert.Equal("REJECTED", recovered.DurableStatus);
        Assert.Empty(restartedAuthority.Reserves);
        Assert.Equal(id, Assert.Single(restartedAuthority.Queries));
        Assert.Equal(AttemptExecutionKind.Reserved,
            (await Execution(restartedAuthority).StartAsync(id.TripId, id.MatchingRound, 1)).Kind);
        Assert.Equal(ids[1], Assert.Single(restartedAuthority.Reserves));
        Assert.Equal(0, await CountAsync("driver_reservation_history", id.ReservationId));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task ConcurrentSameReservation_HasOnePositiveOrNegativeLineage(bool offline)
    {
        var id = (await fixture.SeedAsync())[0];
        if (offline) await OfflineAsync(id);
        var begin = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var calls = Enumerable.Range(0, 8).Select(async _ =>
        {
            await begin.Task;
            return await Authority().ReserveRealAsync(id);
        }).ToArray();
        begin.SetResult();
        var replies = await Task.WhenAll(calls);
        if (offline)
        {
            Assert.All(replies, reply => Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(reply));
            Assert.IsType<ReservationQueryReply.DefinitivelyRejected>(await Authority().QueryRealAsync(id));
            Assert.Equal(1, await CountAsync("driver_reservation_decisions", id.ReservationId));
            Assert.Equal(0, await CountAsync("driver_reservation_history", id.ReservationId));
        }
        else
        {
            Assert.Single(replies.OfType<ReservationReserveReply.Reserved>());
            Assert.Equal(7, replies.OfType<ReservationReserveReply.ReplaySuccess>().Count());
            Assert.IsType<ReservationQueryReply.CurrentlyOwned>(await Authority().QueryRealAsync(id));
            Assert.Equal(0, await CountAsync("driver_reservation_decisions", id.ReservationId));
            Assert.Equal(1, await CountAsync("driver_reservation_history", id.ReservationId));
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ConcurrentCrossDriverPositiveAndNegative_CannotCreateContradictoryDecisions(bool differentTrip)
    {
        var id = (await fixture.SeedAsync())[0];
        var missing = id with { DriverId = id.DriverId + "-missing",
            TripId = differentTrip ? Guid.NewGuid() : id.TripId };
        var begin = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        async Task<ReservationReserveReply> SendAsync(ClaimedAttempt candidate)
        {
            await begin.Task;
            return await Authority().ReserveRealAsync(candidate);
        }
        var calls = new[] { SendAsync(id), SendAsync(missing) };
        begin.SetResult();
        var replies = await Task.WhenAll(calls);
        Assert.Single(replies.OfType<ReservationReserveReply.DifferentReservationConflict>());
        var positive = await CountAsync("driver_reservation_history", id.ReservationId);
        var negative = await CountAsync("driver_reservation_decisions", id.ReservationId);
        Assert.Equal(1, positive + negative);
        if (positive == 1)
        {
            Assert.Single(replies.OfType<ReservationReserveReply.Reserved>());
            Assert.DoesNotContain(replies, reply => reply is ReservationReserveReply.DefinitivelyRejected);
        }
        else
        {
            Assert.Single(replies.OfType<ReservationReserveReply.DefinitivelyRejected>());
            Assert.DoesNotContain(replies, reply => reply is ReservationReserveReply.Reserved);
            await using var db = new DriverDbContext(fixture.DriverOptions);
            Assert.Equal("AVAILABLE", (await db.Drivers.SingleAsync(d => d.DriverId == id.DriverId)).Status);
        }
    }

    [Theory]
    [InlineData("driver")]
    [InlineData("trip")]
    [InlineData("version")]
    public async Task RejectedIdentity_CannotBeRebound(string field)
    {
        var id = (await fixture.SeedAsync())[0];
        await OfflineAsync(id);
        var rejected = Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(await Authority().ReserveRealAsync(id));
        var changed = field switch
        {
            "driver" => id with { DriverId = id.DriverId + "-other" },
            "trip" => id with { TripId = Guid.NewGuid() },
            _ => id with { ObservedDriverVersion = id.ObservedDriverVersion + 1 }
        };
        Assert.IsType<ReservationReserveReply.DifferentReservationConflict>(await Authority().ReserveRealAsync(changed));
        Assert.Equal(rejected, await Authority().ReserveRealAsync(id));
        Assert.Equal(1, await CountAsync("driver_reservation_decisions", id.ReservationId));
        Assert.Equal(0, await CountAsync("driver_reservation_history", id.ReservationId));
    }

    [Fact]
    public async Task LostPositiveReply_RemainsUnknownUntilExactOwnershipQuery()
    {
        var id = (await fixture.SeedAsync())[0];
        var authority = Authority();
        authority.ReserveHook = async (sent, ct) =>
        {
            Assert.IsType<ReservationReserveReply.Reserved>(await authority.ReserveRealAsync(sent, ct));
            throw new TimeoutException("test-only loss after positive commit");
        };
        var result = await Execution(authority).StartAsync(id.TripId, id.MatchingRound, id.Ordinal);
        Assert.Equal("UNKNOWN", result.DurableStatus);
        Assert.IsType<MatchingAttemptClaimOutcome.BlockedByUncertainAttempt>(
            await Claims.TryClaimAsync(id.TripId, id.MatchingRound, 1));
        Assert.Equal(0, await CountAsync("driver_reservation_decisions", id.ReservationId));
        Assert.Equal(AttemptExecutionKind.Reserved,
            (await Execution(Authority()).ReconcileAsync(id.TripId, id.MatchingRound, id.Ordinal)).Kind);
    }

    [Fact]
    public async Task StaleVersionDecision_IsPermanentWithoutChangingDriver()
    {
        var id = (await fixture.SeedAsync())[0];
        var stale = id with { ObservedDriverVersion = id.ObservedDriverVersion - 1 };
        var rejected = Assert.IsType<ReservationReserveReply.DefinitivelyRejected>(await Authority().ReserveRealAsync(stale));
        Assert.Equal("version-conflict", rejected.Reason);
        Assert.Equal(stale.ObservedDriverVersion, rejected.ExpectedVersion);
        Assert.Equal(rejected, await Authority().ReserveRealAsync(stale));
        Assert.IsType<ReservationQueryReply.DefinitivelyRejected>(await Authority().QueryRealAsync(stale));
        await using var db = new DriverDbContext(fixture.DriverOptions);
        var row = await db.Drivers.SingleAsync(d => d.DriverId == id.DriverId);
        Assert.Equal(id.ObservedDriverVersion, row.Version);
        Assert.Equal("AVAILABLE", row.Status);
        Assert.Equal(0, await CountAsync("driver_reservation_history", id.ReservationId));
    }
}

