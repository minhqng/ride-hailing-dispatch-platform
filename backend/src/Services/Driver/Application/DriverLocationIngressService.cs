using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

public enum DriverLocationIngressStatus { Accepted, NotFound, Stale, StaleFix, StateConflict, Invalid, Unknown }
public sealed record DriverLocationIngressResult(DriverLocationIngressStatus Status,
    DriverStateReadOutcome.Found? State = null, ProjectionOutcome? Projection = null);

// Session/sequence acceptance is durable Driver authority. Redis is contacted
// only after releasing the authoritative row lock and committing that evidence.
public sealed class DriverLocationIngressService(DbContextOptions<DriverDbContext> options,
    DriverProjectionUpdater projection, TimeProvider clock)
{
    public async Task<DriverLocationIngressResult> AcceptAsync(string driverId, LocationSample sample,
        long epoch = 0, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId) || epoch < 0 || !LocationValidator.IsValid(sample) ||
            sample.CapturedAt.ToUniversalTime() > clock.GetUtcNow().UtcDateTime + GoOnlineService.FutureSkewTolerance)
            return new(DriverLocationIngressStatus.Invalid);
        DriverStateReadOutcome.Found state;
        // PostgreSQL timestamp precision is microseconds; normalize before
        // binding replay identity so a roundtrip cannot change that binding.
        var utc = sample.CapturedAt.ToUniversalTime();
        var capturedAt = new DateTime(utc.Ticks - utc.Ticks % 10, DateTimeKind.Utc);
        try
        {
            await using var db = new DriverDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            var rows = await db.Drivers.FromSqlInterpolated($"SELECT * FROM drivers WHERE driver_id = {driverId} FOR UPDATE").ToListAsync(ct);
            var row = rows.SingleOrDefault();
            if (row is null) return new(DriverLocationIngressStatus.NotFound);
            // docs/01 §10.4: state and location are separate dimensions. A
            // RESERVED Driver may advance location metadata only — the derived
            // status stays RESERVED, GEO membership stays removed (the
            // projection function owns that), and the reservation, assignment
            // and version are untouched — so the position stays fresh for the
            // release re-index (§6.14). OFFLINE stays rejected: §11.2 forbids
            // silent offline background tracking.
            if (row.Status is not (DriverRowStatuses.Available or DriverRowStatuses.OnTrip
                or DriverRowStatuses.Reserved))
                return new(DriverLocationIngressStatus.StateConflict);
            if (epoch != row.SessionEpoch || row.LifecycleSessionId != sample.DeviceSessionId ||
                string.IsNullOrWhiteSpace(row.LifecycleSessionId))
                return new(DriverLocationIngressStatus.Stale);
            if (sample.CapturedAt.ToUniversalTime() < row.UpdatedAt) return new(DriverLocationIngressStatus.StaleFix);
            state = DriverStateReader.ToFound(row);
            var duplicate = row.LocationSequenceNo == sample.SequenceNo && row.LocationMessageId == sample.MessageId;
            if (duplicate)
            {
                if (row.LocationCapturedAt != capturedAt || row.LocationLat != sample.Lat ||
                    row.LocationLon != sample.Lon || row.LocationAccuracyMeters != sample.AccuracyMeters)
                    return new(DriverLocationIngressStatus.Stale);
                // A genuine retry may repair a lost/degraded post-commit
                // projection. It cannot alter the durable accepted sample.
                await tx.RollbackAsync(ct);
            }
            else
            {
                if (sample.SequenceNo <= Math.Max(row.LifecycleSequenceNo ?? -1, row.LocationSequenceNo ?? -1) ||
                    row.LocationCapturedAt is not null && sample.CapturedAt.ToUniversalTime() < row.LocationCapturedAt.Value)
                    return new(DriverLocationIngressStatus.Stale);
                await db.Database.ExecuteSqlInterpolatedAsync($"""
                UPDATE drivers SET location_sequence_no = {sample.SequenceNo}, location_message_id = {sample.MessageId},
                    location_captured_at = {capturedAt}, location_lat = {sample.Lat},
                    location_lon = {sample.Lon}, location_accuracy_meters = {sample.AccuracyMeters}
                WHERE driver_id = {driverId} AND session_epoch = {epoch}
                """, ct);
                await tx.CommitAsync(ct);
            }
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            return new(DriverLocationIngressStatus.Unknown);
        }
        var projected = await projection.UpdateAsync(driverId, state.Status, state.Version, sample, ct, epoch);
        return new(DriverLocationIngressStatus.Accepted, state, projected);
    }
}
