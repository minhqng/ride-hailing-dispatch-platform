using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Matching.Infrastructure.Persistence;

// Matching-owned persistence boundary (Slice 2). Owns ONLY Matching schema
// inside matching_db: no Trip / Driver / Payment / Saga / Outbox objects.
// Cross-service writes are forbidden (docs/01 §2.4); Driver reservation and
// Trip state are reached through explicit contracts in later slices, never
// through this context.
public sealed class MatchingDbContext : DbContext
{
    public const string ConnectionStringName = "MatchingDatabase";

    // Physical constraint names. The application service narrows
    // PostgreSQL 23505 handling to exactly RoundPkName: any other unique
    // violation (attempt PK, reservation UNIQUE, unexpected) stays loud.
    public const string RoundPkName = "PK_matching_rounds";
    public const string AttemptPkName = "PK_matching_attempts";
    public const string ReservationUniqueName = "UQ_matching_attempts_reservation_id";
    public const string AttemptRoundFkName = "FK_matching_attempts_round";

    public MatchingDbContext(DbContextOptions<MatchingDbContext> options)
        : base(options)
    {
    }

    public DbSet<MatchingRoundRecord> MatchingRounds => Set<MatchingRoundRecord>();

    public DbSet<MatchingAttemptRecord> MatchingAttempts => Set<MatchingAttemptRecord>();

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<MatchingRoundRecord>(entity =>
        {
            entity.ToTable("matching_rounds");
            entity.HasKey(r => new { r.TripId, r.MatchingRound }).HasName(RoundPkName);
            entity.Property(r => r.TripId).HasColumnName("trip_id");
            entity.Property(r => r.MatchingRound).HasColumnName("matching_round");
            entity.Property(r => r.Status).HasColumnName("status").IsRequired().HasMaxLength(32);
            entity.Property(r => r.RankingConfigVersion).HasColumnName("ranking_config_version").IsRequired().HasMaxLength(32);
            entity.Property(r => r.EvaluatedAt).HasColumnName("evaluated_at");
            entity.Property(r => r.RadiusMeters).HasColumnName("radius_meters");
            entity.Property(r => r.CandidateBudget).HasColumnName("candidate_budget");
            entity.Property(r => r.FreshnessThresholdSeconds).HasColumnName("freshness_threshold_seconds");
            entity.Property(r => r.RequiredCapability).HasColumnName("required_capability").HasMaxLength(64);
            entity.Property(r => r.SnapshotJson).HasColumnName("snapshot").HasColumnType("jsonb").IsRequired();
            entity.Property(r => r.CreatedAt).HasColumnName("created_at");
            entity.Property(r => r.UpdatedAt).HasColumnName("updated_at");

            // Invariant RHI-009 (one logical round per identity): the PK is
            // the duplicate-create arbiter. Round numbers are Trip-supplied
            // epochs, never negative. W5 owns only PROCESSING; the CHECK is
            // expanded by migration when later behavior needs more states.
            entity.ToTable(t =>
            {
                t.HasCheckConstraint("CK_matching_rounds_round_nonnegative", "matching_round >= 0");
                t.HasCheckConstraint("CK_matching_rounds_status_w5", "status IN ('PROCESSING')");
            });
        });

        modelBuilder.Entity<MatchingAttemptRecord>(entity =>
        {
            entity.ToTable("matching_attempts");
            entity.HasKey(a => new { a.TripId, a.MatchingRound, a.Ordinal }).HasName(AttemptPkName);
            entity.Property(a => a.TripId).HasColumnName("trip_id");
            entity.Property(a => a.MatchingRound).HasColumnName("matching_round");
            entity.Property(a => a.Ordinal).HasColumnName("ordinal");
            entity.Property(a => a.DriverId).HasColumnName("driver_id").IsRequired().HasMaxLength(128);
            entity.Property(a => a.ReservationId).HasColumnName("reservation_id");
            entity.Property(a => a.ObservedDriverVersion).HasColumnName("observed_driver_version");
            entity.Property(a => a.Status).HasColumnName("status").IsRequired().HasMaxLength(32);
            entity.Property(a => a.CreatedAt).HasColumnName("created_at");

            // One reservation identity maps to one logical attempt ever
            // (docs/00 §5.1, docs/01 §1.3 rule 2): a duplicate persisted
            // reservationId is always a defect, never replay convergence.
            entity.HasIndex(a => a.ReservationId).IsUnique().HasDatabaseName(ReservationUniqueName);

            // Same-service FK only: attempt rows cannot exist without their
            // canonical round/snapshot. No Trip / Driver FK by design.
            entity.HasOne<MatchingRoundRecord>()
                .WithMany(r => r.Attempts)
                .HasForeignKey(a => new { a.TripId, a.MatchingRound })
                .HasConstraintName(AttemptRoundFkName)
                .OnDelete(DeleteBehavior.Cascade);

            // Ordinal is a dense 0-based position, never remapped. Version 0
            // is valid per the W4/Slice-1 contract, so the bound is >= 0.
            // W5 owns only READY.
            entity.ToTable(t =>
            {
                t.HasCheckConstraint("CK_matching_attempts_ordinal_nonnegative", "ordinal >= 0");
                t.HasCheckConstraint("CK_matching_attempts_version_nonnegative", "observed_driver_version >= 0");
                t.HasCheckConstraint("CK_matching_attempts_status_w5", "status IN ('READY')");
            });
        });

        // No (tripId, matchingRound, driverId) uniqueness constraint by
        // decision: W5 builds the entire immutable initial sequence
        // atomically from a ranked set that construction already rejects
        // duplicates in (MatchingRoundSnapshot.Create). A DB constraint is
        // added only when a later slice gives that tuple its own invariant
        // (e.g. staged appends with explicit semantics).
    }
}

// Design-time factory for reproducible `dotnet ef` migrations. The connection
// string is never opened during scaffolding (model building only); runtime
// configuration comes from ConnectionStrings:MatchingDatabase.
public sealed class MatchingDbContextFactory : IDesignTimeDbContextFactory<MatchingDbContext>
{
    public MatchingDbContext CreateDbContext(string[] args)
    {
        var options = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql("Host=localhost;Database=matching_db;Username=matching_app;Password=design-time-only")
            .Options;

        return new MatchingDbContext(options);
    }
}
