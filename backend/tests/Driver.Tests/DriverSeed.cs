using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

// Shared seeding/loading helpers for W6 PostgreSQL suites. Seeding uses
// plain EF inserts (test setup only) — never the production locking path.
internal static class DriverSeed
{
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
}

