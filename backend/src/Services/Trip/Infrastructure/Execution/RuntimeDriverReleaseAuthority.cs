using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Infrastructure.Execution;

public sealed class RuntimeDriverReleaseAuthority(IServiceScopeFactory scopes) : IDriverReleaseAuthority
{
    public async Task<DriverReleaseVerdict> ReleaseAsync(DriverReleaseInvocation invocation, CancellationToken ct)
    {
        using var scope = scopes.CreateScope();
        var options = scope.ServiceProvider.GetRequiredService<DbContextOptions<TripDbContext>>();
        var driver = scope.ServiceProvider.GetRequiredService<DriverAuthorityClient>();
        var dispatch = scope.ServiceProvider.GetRequiredService<TripDriverDispatch>();
        var id = TripOutboxMessage.Identity(invocation.TripId, "driver-release/" + invocation.ReservationId.ToString("D"));
        await using var db = new TripDbContext(options);
        var obligation = await db.CleanupIntents.AsNoTracking().SingleOrDefaultAsync(x =>
            x.TripId == invocation.TripId && x.Kind == "ReleaseReservation" && x.Identity == invocation.ReservationId.ToString("D"), ct);
        if (obligation is null || obligation.DriverId != invocation.DriverId)
            return new DriverReleaseVerdict.ValidationFailure("No exact durable release obligation.");
        var existing = await db.DriverOperations.AsNoTracking().SingleOrDefaultAsync(x => x.Kind == "Release" && x.OperationId == id, ct);
        if (existing is null)
        {
            DriverAssignmentState? assignment;
            try { assignment = await driver.AssignmentAsync(invocation.DriverId, ct); }
            catch (Exception ex) when (!ct.IsCancellationRequested && ex is HttpRequestException or TaskCanceledException or JsonException)
            { return new DriverReleaseVerdict.Unknown("Driver authority unavailable."); }
            // The Driver's assignment is the authority for what it currently holds. A Driver
            // that answers "no such driver" cannot still hold this reservation, but a 404 is
            // also what a missing route or a version skew produces, so it must not be read as
            // proof that the release took effect: settle it terminally as NotFound for the
            // operator instead of completing an obligation nobody confirmed.
            if (assignment is null)
                return new DriverReleaseVerdict.NotFound();
            // The row exists and names a different reservation, so this exact reservation is no
            // longer held and the release has already taken effect (the offer expired, a newer
            // matching round superseded it, or the Driver was freed). Re-preparing a release
            // could never succeed and would park a satisfied obligation on retry exhaustion.
            // A Driver still holding this reservation under a different trip or round stays
            // UNKNOWN below, so the fence and fail-closed handling are unchanged.
            if (assignment.ReservationId != invocation.ReservationId)
                return new DriverReleaseVerdict.ReplayAlreadyReleased();
            if (assignment.TripId != invocation.TripId ||
                assignment.MatchingRound is null || assignment.MatchingRound != obligation.MatchingRound)
                return new DriverReleaseVerdict.Unknown("Exact release request cannot yet be reconciled.");
            // Serialize preparation with the owning Trip; never hold this lock across HTTP.
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            await db.Trips.FromSqlInterpolated($"SELECT * FROM trips WHERE trip_id = {invocation.TripId} FOR UPDATE").LoadAsync(ct);
            existing = await db.DriverOperations.SingleOrDefaultAsync(x => x.Kind == "Release" && x.OperationId == id, ct);
            if (existing is null)
            {
                var command = new DriverRuntimeCommand(id, invocation.TripId, invocation.DriverId,
                    invocation.ReservationId, assignment.MatchingRound.Value, assignment.Version, invocation.TripId.ToString("D"));
                db.DriverOperations.Add(new() { OperationId = id, TripId = invocation.TripId, DriverId = invocation.DriverId,
                    ReservationId = invocation.ReservationId, Kind = "Release", CommandJson = JsonSerializer.Serialize(command),
                    ExpectedTripVersion = db.Trips.Local.Single(x => x.TripId == invocation.TripId).Version,
                    CreatedAt = DateTime.UtcNow, NextAttemptAt = DateTime.UtcNow });
                await db.SaveChangesAsync(ct);
            }
            await tx.CommitAsync(ct);
        }
        else if (existing.TripId != invocation.TripId || existing.DriverId != invocation.DriverId || existing.ReservationId != invocation.ReservationId || existing.Kind != "Release")
            return new DriverReleaseVerdict.ValidationFailure("Release operation identity conflict.");
        var status = await dispatch.DispatchAsync(id, ct, "Release");
        return status switch
        {
            "CONFIRMED" => new DriverReleaseVerdict.ReplayAlreadyReleased(),
            "REQUIRES_REVIEW" => new DriverReleaseVerdict.StaleReservationConflict("Exact release refused; review required."),
            _ => new DriverReleaseVerdict.Unknown("Release result unconfirmed; retry the original operation.")
        };
    }
}
