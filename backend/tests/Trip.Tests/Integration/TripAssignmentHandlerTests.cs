using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripAssignmentHandlerTests(TripPostgresFixture fixture)
{
    private static readonly DateTime Now = new(2026, 10, 15, 0, 0, 0, DateTimeKind.Utc);

    private DbContextOptions<TripDbContext> Options(params IInterceptor[] interceptors) =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(fixture.ConnectionString)
            .AddInterceptors(interceptors).Options;

    private async Task<RecordDriverReservationCommand> SeedAsync()
    {
        await using var db = new TripDbContext(Options());
        await db.Database.MigrateAsync();
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "assignment-" + Guid.NewGuid(),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", Now), Now);
        await new TripRepository(db).AddAsync(trip);
        return new(trip.TripId, "driver-a", Guid.NewGuid(), 0, trip.Version);
    }

    [Fact]
    public async Task ConfirmedReservation_Persists_AndExactRetryDoesNotWrite()
    {
        var command = await SeedAsync();
        var handler = new RecordDriverReservationHandler(Options());
        var applied = await handler.HandleAsync(command, Now);
        var replay = await handler.HandleAsync(command, Now.AddMinutes(1));
        Assert.Equal(RecordDriverReservationStatus.Applied, applied.Status);
        Assert.Equal(RecordDriverReservationStatus.Replay, replay.Status);
        Assert.Equal(2, replay.Snapshot!.Version);
        Assert.Equal(applied.Snapshot!.UpdatedAt, replay.Snapshot.UpdatedAt);
        Assert.Equal(command.ReservationId, replay.Snapshot.ReservationId);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ConcurrentWriters_HaveOneDurableAssignment(bool sameIdentity)
    {
        var first = await SeedAsync();
        var second = sameIdentity ? first : first with { DriverId = "driver-b", ReservationId = Guid.NewGuid() };
        // Both contexts reach SaveChanges after loading the SAME base revision.
        // This forces real competing UPDATEs, not two sequential fast paths.
        var options = Options(new SaveBarrier());
        var results = await Task.WhenAll(
            new RecordDriverReservationHandler(options).HandleAsync(first, Now),
            new RecordDriverReservationHandler(options).HandleAsync(second, Now));
        Assert.Single(results, r => r.Status == RecordDriverReservationStatus.Applied);
        Assert.Single(results, r => r.Status == (sameIdentity
            ? RecordDriverReservationStatus.Replay : RecordDriverReservationStatus.Rejected));
        var winner = results.Single(r => r.Status == RecordDriverReservationStatus.Applied).Snapshot!;
        var final = await new CommittedRideReader(Options()).GetTripAsync(first.TripId);
        Assert.Equal(2, final!.Version);
        Assert.Equal(TripState.DriverReserved, final.State);
        Assert.Equal(winner.AssignedDriverId, final.AssignedDriverId);
        Assert.Equal(winner.ReservationId, final.ReservationId);
    }

    [Fact]
    public async Task LostCommitAcknowledgement_ReconcilesUsingFreshCommittedRead()
    {
        var command = await SeedAsync();
        var result = await new RecordDriverReservationHandler(Options(new LostAcknowledgement()))
            .HandleAsync(command, Now);
        Assert.Equal(RecordDriverReservationStatus.Replay, result.Status);
        Assert.Equal(2, result.Snapshot!.Version);
        var retry = await new RecordDriverReservationHandler(Options()).HandleAsync(command, Now);
        Assert.Equal(RecordDriverReservationStatus.Replay, retry.Status);
        Assert.Equal(2, retry.Snapshot!.Version);
    }

    [Fact]
    public async Task RejectedInputs_LeaveMatchingSnapshotUntouched()
    {
        var command = await SeedAsync();
        var handler = new RecordDriverReservationHandler(Options());
        Assert.Equal(RecordDriverReservationStatus.Rejected,
            (await handler.HandleAsync(command with { MatchingRound = 1 }, Now)).Status);
        Assert.Equal(RecordDriverReservationStatus.VersionConflict,
            (await handler.HandleAsync(command with { ExpectedTripVersion = 2 }, Now)).Status);
        Assert.Equal(RecordDriverReservationStatus.Invalid,
            (await handler.HandleAsync(command with { ReservationId = Guid.Empty }, Now)).Status);
        var final = await new CommittedRideReader(Options()).GetTripAsync(command.TripId);
        Assert.Equal(1, final!.Version);
        Assert.Null(final.ReservationId);
    }

    [Fact]
    public async Task FailureBeforeWrite_IsUnknown_AndSameCommandCanRetry()
    {
        var command = await SeedAsync();
        var result = await new RecordDriverReservationHandler(Options(new FailedWrite()))
            .HandleAsync(command, Now);
        Assert.Equal(RecordDriverReservationStatus.Unknown, result.Status);
        Assert.Null(result.Snapshot);
        var beforeRetry = (await new CommittedRideReader(Options()).GetTripAsync(command.TripId))!;
        Assert.Equal(1, beforeRetry.Version);
        Assert.Null(beforeRetry.ReservationId);
        var retry = await new RecordDriverReservationHandler(Options()).HandleAsync(command, Now);
        Assert.Equal(RecordDriverReservationStatus.Applied, retry.Status);
    }

    [Fact]
    public async Task LateRoundZero_CannotAssignRoundOne()
    {
        var command = await SeedAsync();
        // Seed a recovered round, without adding W11 recovery behavior here.
        await using (var db = new TripDbContext(Options()))
            await db.Trips.Where(t => t.TripId == command.TripId)
                .ExecuteUpdateAsync(s => s.SetProperty(t => t.MatchingRound, 1));
        var handler = new RecordDriverReservationHandler(Options());
        Assert.Equal(RecordDriverReservationStatus.Rejected, (await handler.HandleAsync(command, Now)).Status);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await handler.HandleAsync(command with { MatchingRound = 1 }, Now)).Status);
        Assert.Equal(RecordDriverReservationStatus.Rejected, (await handler.HandleAsync(command, Now)).Status);
    }

    [Fact]
    public async Task TerminalRetainedAssignment_IsNotSuccessfulReplay()
    {
        var command = await SeedAsync();
        var handler = new RecordDriverReservationHandler(Options());
        await handler.HandleAsync(command, Now);
        await using (var db = new TripDbContext(Options()))
        {
            var repo = new TripRepository(db);
            var trip = (await repo.GetAsync(command.TripId))!;
            trip.CancelBeforeStart(Now);
            await repo.SaveAsync(trip);
        }
        var result = await handler.HandleAsync(command, Now);
        Assert.Equal(RecordDriverReservationStatus.CleanupRequired, result.Status);
        Assert.Equal(TripState.Cancelled, result.Snapshot!.State);
        Assert.Equal(3, result.Snapshot.Version);
    }

    [Fact]
    public async Task CancellationRacingAssignment_NeverReactivatesTerminalTrip()
    {
        var command = await SeedAsync();
        var options = Options(new SaveBarrier());
        await using var cancelDb = new TripDbContext(options);
        var repo = new TripRepository(cancelDb);
        var trip = (await repo.GetAsync(command.TripId))!;
        trip.CancelBeforeStart(Now);
        var assignTask = new RecordDriverReservationHandler(options).HandleAsync(command, Now);
        var cancelError = await Record.ExceptionAsync(() => repo.SaveAsync(trip));
        var assigned = await assignTask;
        var final = (await new CommittedRideReader(Options()).GetTripAsync(command.TripId))!;
        Assert.Equal(2, final.Version);
        if (cancelError is null)
        {
            Assert.Equal(TripState.Cancelled, final.State);
            Assert.Null(final.ReservationId);
            Assert.Contains(assigned.Status, new[] { RecordDriverReservationStatus.Rejected, RecordDriverReservationStatus.CleanupRequired });
        }
        else
        {
            Assert.IsType<TripConcurrencyConflictException>(cancelError);
            Assert.Equal(TripState.DriverReserved, final.State);
            Assert.Equal(command.ReservationId, final.ReservationId);
            Assert.Equal(RecordDriverReservationStatus.Applied, assigned.Status);
        }
    }

    private sealed class SaveBarrier : SaveChangesInterceptor
    {
        private int arrivals;
        private readonly TaskCompletionSource ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<InterceptionResult<int>> SavingChangesAsync(
            DbContextEventData eventData, InterceptionResult<int> result, CancellationToken cancellationToken = default)
        {
            if (Interlocked.Increment(ref arrivals) == 2) ready.TrySetResult();
            await ready.Task.WaitAsync(TimeSpan.FromSeconds(20), cancellationToken);
            return result;
        }
    }

    private sealed class LostAcknowledgement : SaveChangesInterceptor
    {
        public override ValueTask<int> SavedChangesAsync(
            SaveChangesCompletedEventData eventData, int result, CancellationToken cancellationToken = default) =>
            throw new IOException("Test-only response loss after the database committed.");
    }

    private sealed class FailedWrite : SaveChangesInterceptor
    {
        public override ValueTask<InterceptionResult<int>> SavingChangesAsync(
            DbContextEventData eventData, InterceptionResult<int> result, CancellationToken cancellationToken = default) =>
            throw new IOException("Test-only transport failure before UPDATE.");
    }
}
