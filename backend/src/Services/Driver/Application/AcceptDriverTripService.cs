using System.Text.Json;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Driver.Application;

public sealed class AcceptDriverTripService(DbContextOptions<DriverDbContext> options, TimeProvider clock,
    IConfiguration? configuration = null)
{
    // Server-authoritative offer window. A local countdown/clock can never
    // extend or shorten it; Accept refuses the exact expired reservation.
    private readonly int _offerTtlSeconds = OfferTtl(configuration);

    public async Task<DriverRuntimeResult> AcceptAsync(DriverRuntimeCommand command, long sessionEpoch,
        string sessionId, CancellationToken ct)
    {
        if (!Valid(command)) return new("ValidationFailure");
        var json = JsonSerializer.Serialize(command);
        try
        {
            await using var db = new DriverDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(ct);
            // Same operation on different Drivers must arbitrate before row locks.
            await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({command.OperationId.ToString()}, 0))", ct);
            var row = await ReserveDriverService.LockRowAsync(db, command.DriverId, ct);
            var driver = await db.Drivers.AsNoTracking().SingleOrDefaultAsync(x => x.DriverId == command.DriverId, ct);
            if (driver is null) return new("NotFound");
            if (driver.SessionEpoch != sessionEpoch || driver.LifecycleSessionId != sessionId) return new("Unauthorized");
            var prior = await db.RuntimeOperations.FindAsync(["Accept", command.OperationId], ct);
            if (prior is not null)
                return prior.Kind == "Accept" && prior.CommandJson == json ? new("Replay", prior.Version) : new("Conflict");
            if (row is null || row.Status != DriverStatus.Reserved || row.ReservedTripId != command.TripId ||
                row.ReservationId != command.ReservationId || row.Version != command.ExpectedVersion) return new("Conflict");
            var history = await db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.ReservationId == command.ReservationId, ct);
            if (history is null || history.DriverId != command.DriverId || history.TripId != command.TripId ||
                history.MatchingRound != command.MatchingRound || history.ReleasedAt is not null ||
                history.StartedAt is not null || history.CompletedAt is not null) return new("Conflict");
            // A second logical acceptance cannot create another fact for one reservation.
            if (await db.RuntimeOperations.AnyAsync(x => x.Kind == "Accept" && x.ReservationId == command.ReservationId, ct))
                return new("Conflict");
            var now = clock.GetUtcNow().UtcDateTime;
            // RHI-021: the server owns offer expiry. This check is independent of
            // every client-provided deadline and precedes the only Accept write.
            if (history.ReservedAt.AddSeconds(_offerTtlSeconds) <= now)
                return new("Conflict");
            var version = checked(row.Version + 1);
            var changed = await db.Database.ExecuteSqlInterpolatedAsync($"UPDATE drivers SET version = {version}, updated_at = {now} WHERE driver_id = {command.DriverId} AND version = {row.Version}", ct);
            if (changed != 1) throw new InvalidOperationException("Acceptance must update exactly one authoritative Driver row.");
            db.RuntimeOperations.Add(new() { OperationId = command.OperationId, Kind = "Accept", CommandJson = json,
                DriverId = command.DriverId, ReservationId = command.ReservationId, Version = version, CommittedAt = now });
            await DriverOutboxWriter.WriteAsync(db, command.DriverId, version, "DriverAccepted", now,
                new(command.MatchingRound, command.CorrelationId, command.OperationId.ToString("D")),
                command.TripId, command.ReservationId, ct: ct, operationId: command.OperationId);
            await tx.CommitAsync(ct);
            return new("Applied", version);
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct)) { return new("UnknownOutcome"); }
    }

    private static int OfferTtl(IConfiguration? configuration) =>
        configuration is null
            ? RideHailing.Messaging.DriverOfferTtl.DefaultSeconds
            : RideHailing.Messaging.DriverOfferTtl.Resolve(configuration);

    public static bool Valid(DriverRuntimeCommand c) => c.SchemaVersion == 1 && c.OperationId != Guid.Empty &&
        c.TripId != Guid.Empty && c.ReservationId != Guid.Empty && !string.IsNullOrWhiteSpace(c.DriverId) &&
        c.DriverId.Length <= 128 && c.ExpectedVersion >= 0 && c.ExpectedVersion < int.MaxValue && c.MatchingRound >= 0 &&
        !string.IsNullOrWhiteSpace(c.CorrelationId) && c.CorrelationId.Length <= 128 &&
        System.Text.Encoding.UTF8.GetByteCount(c.CorrelationId) <= byte.MaxValue;
}
