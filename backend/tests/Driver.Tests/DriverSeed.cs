using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

// Shared seeding/loading helpers for W6 PostgreSQL suites. Seeding uses
// plain EF inserts (test setup only) — never the production locking path.
internal static class DriverSeed
{
    public static async Task SeedOfflineAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        int version,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        db.Drivers.Add(DriverRecord.Create(
            driverId, DriverRowStatuses.Offline, version, null, null, DriverBuilders.T0.UtcDateTime));
        await db.SaveChangesAsync(ct);
    }

    public static async Task SeedAvailableAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        int version,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        db.Drivers.Add(DriverRecord.Available(driverId, version, DriverBuilders.T0.UtcDateTime));
        await db.SaveChangesAsync(ct);
    }

    public static async Task SeedAsync(
        DbContextOptions<DriverDbContext> options,
        DriverRecord record,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        db.Drivers.Add(record);
        await db.SaveChangesAsync(ct);
    }

    public static async Task<DriverRecord?> LoadAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        return await db.Drivers.AsNoTracking()
            .SingleOrDefaultAsync(d => d.DriverId == driverId, ct);
    }

    /// <summary>
    /// Seeds a VALID W7 reserved state: current RESERVED(R,T) row plus the
    /// required active history row (what the W7 migration backfill plus the
    /// W7 reserve path guarantee). Never seed one without the other.
    /// </summary>
    public static async Task SeedReservedAsync(
        DbContextOptions<DriverDbContext> options,
        string driverId,
        int version,
        Guid reservationId,
        Guid tripId,
        CancellationToken ct = default)
    {
        var now = DriverBuilders.T0.UtcDateTime;
        await using var db = new DriverDbContext(options);
        db.Drivers.Add(DriverRecord.Create(
            driverId, DriverRowStatuses.Reserved, version, reservationId, tripId, now));
        db.ReservationHistory.Add(DriverReservationHistoryRecord.AtReserve(
            reservationId, driverId, tripId, now, version));
        await db.SaveChangesAsync(ct);
    }

    public static async Task<DriverReservationHistoryRecord?> LoadHistoryAsync(
        DbContextOptions<DriverDbContext> options,
        Guid reservationId,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        return await db.ReservationHistory.AsNoTracking()
            .SingleOrDefaultAsync(h => h.ReservationId == reservationId, ct);
    }

    public static async Task<long> CountHistoryAsync(
        DbContextOptions<DriverDbContext> options,
        CancellationToken ct = default)
    {
        await using var db = new DriverDbContext(options);
        return await db.ReservationHistory.AsNoTracking().LongCountAsync(ct);
    }
}

