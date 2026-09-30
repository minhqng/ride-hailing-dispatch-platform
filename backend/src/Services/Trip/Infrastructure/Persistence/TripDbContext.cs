using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Trip.Infrastructure.Persistence;

// Trip-owned persistence boundary. Owns ONLY Trip schema inside trip_db:
// no Driver / Matching / Payment / Saga / Outbox / PickupChallenge objects.
// Cross-service writes are forbidden (docs/01 §2.4); other services are
// reached through explicit contracts, never through this context.
public sealed class TripDbContext : DbContext
{
    public const string ConnectionStringName = "TripDatabase";

    public TripDbContext(DbContextOptions<TripDbContext> options)
        : base(options)
    {
    }

    public DbSet<TripRecord> Trips => Set<TripRecord>();

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<TripRecord>(entity =>
        {
            entity.ToTable("trips");
            entity.HasKey(r => r.TripId);
            entity.Property(r => r.TripId).HasColumnName("trip_id");
            entity.Property(r => r.RiderId).HasColumnName("rider_id").IsRequired().HasMaxLength(128);
            entity.Property(r => r.State).HasColumnName("state").IsRequired().HasMaxLength(32);
            entity.Property(r => r.MatchingRound).HasColumnName("matching_round");
            entity.Property(r => r.Version).HasColumnName("version").IsConcurrencyToken();
            entity.Property(r => r.CreatedAt).HasColumnName("created_at");
            entity.Property(r => r.UpdatedAt).HasColumnName("updated_at");
            // Slice-1 authority columns: nullable migration bridge for W3 rows
            // (see TripRecord). Coordinates use double precision; money uses
            // bigint minor units; timestamps are timestamptz (UTC).
            entity.Property(r => r.PickupLatitude).HasColumnName("pickup_latitude");
            entity.Property(r => r.PickupLongitude).HasColumnName("pickup_longitude");
            entity.Property(r => r.DropoffLatitude).HasColumnName("dropoff_latitude");
            entity.Property(r => r.DropoffLongitude).HasColumnName("dropoff_longitude");
            entity.Property(r => r.FareAmountMinor).HasColumnName("fare_amount_minor");
            entity.Property(r => r.FareCurrency).HasColumnName("fare_currency").HasMaxLength(8);
            entity.Property(r => r.FarePriceVersion).HasColumnName("fare_price_version").HasMaxLength(32);
            entity.Property(r => r.FareFrozenAt).HasColumnName("fare_frozen_at");
        });
    }
}

// Design-time factory for reproducible `dotnet ef` migrations. The connection
// string is never opened during scaffolding (model building only); runtime
// configuration comes from ConnectionStrings:TripDatabase.
public sealed class TripDbContextFactory : IDesignTimeDbContextFactory<TripDbContext>
{
    public TripDbContext CreateDbContext(string[] args)
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql("Host=localhost;Database=trip_db;Username=trip_app;Password=design-time-only")
            .Options;

        return new TripDbContext(options);
    }
}
