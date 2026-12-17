using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Matching.Infrastructure.Persistence;

// Matching-owned persistence, including local pending outgoing intent. No Trip, Driver or
// Payment objects and no cross-service writes.
public sealed class MatchingDbContext : DbContext
{
    public const string ConnectionStringName = "MatchingDatabase";

    // Physical constraint names. 23505 handling is narrowed to RoundPkName (duplicate round) and
    // RoundClaimIndexName (partial-unique claim index over (trip_id, matching_round) WHERE
    // status IN ('IN_FLIGHT','UNKNOWN','RESERVED'), classified only after re-reading committed
    // state). Every other unique violation stays loud.
    public const string RoundPkName = "PK_matching_rounds";
    public const string AttemptPkName = "PK_matching_attempts";
    public const string ReservationUniqueName = "UQ_matching_attempts_reservation_id";
    public const string AttemptRoundFkName = "FK_matching_attempts_round";
    public const string AttemptStatusCheckW5Name = "CK_matching_attempts_status_w5";
    public const string AttemptStatusCheckW7Name = "CK_matching_attempts_status_w7";
    public const string RoundClaimIndexName = "UX_matching_attempts_round_claim";

    public MatchingDbContext(DbContextOptions<MatchingDbContext> options)
        : base(options)
    {
    }

    public DbSet<MatchingRoundRecord> MatchingRounds => Set<MatchingRoundRecord>();

    public DbSet<MatchingAttemptRecord> MatchingAttempts => Set<MatchingAttemptRecord>();
    public DbSet<MatchingInputRecord> MatchingInputs => Set<MatchingInputRecord>();
    public DbSet<MatchingReceiptRecord> MatchingReceipts => Set<MatchingReceiptRecord>();
    public DbSet<MatchingStageRecord> MatchingStages => Set<MatchingStageRecord>();
    public DbSet<MatchingOutboxRecord> MatchingOutbox => Set<MatchingOutboxRecord>();
    public DbSet<MatchingCancellationRecord> MatchingCancellations => Set<MatchingCancellationRecord>();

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
            entity.Property(r => r.Progressive).HasColumnName("progressive").HasDefaultValue(false);
            entity.Property(r => r.CurrentStage).HasColumnName("current_stage").HasDefaultValue(-1);
            entity.Property(r => r.WorkflowRevision).HasColumnName("workflow_revision").HasDefaultValue(0L);
            entity.Property(r => r.CancelRequested).HasColumnName("cancel_requested").HasDefaultValue(false);
            entity.Property(r => r.CancellationSourceVersion).HasColumnName("cancellation_source_version");
            entity.Property(r => r.WinningReservationId).HasColumnName("winning_reservation_id");
            entity.Property(r => r.SelectedDriverId).HasColumnName("selected_driver_id").HasMaxLength(128);
            entity.Property(r => r.ResultIdentity).HasColumnName("result_identity");

            // One logical round per identity: the PK arbitrates duplicate creates. Round numbers
            // are Trip-supplied epochs, never negative.
            entity.ToTable(t =>
            {
                t.HasCheckConstraint("CK_matching_rounds_round_nonnegative", "matching_round >= 0");
                t.HasCheckConstraint("CK_matching_rounds_status_w5", "status IN ('PROCESSING', 'RESERVED', 'NO_DRIVER', 'CANCELLED')");
                t.HasCheckConstraint("CK_matching_rounds_workflow", "current_stage BETWEEN -1 AND 2 AND workflow_revision >= 0 AND (progressive OR (status = 'PROCESSING' AND current_stage = -1))");
                t.HasCheckConstraint("CK_matching_rounds_result", "(status = 'PROCESSING' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'NO_DRIVER' AND current_stage = 2 AND result_identity IS NOT NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'RESERVED' AND result_identity IS NOT NULL AND winning_reservation_id IS NOT NULL AND selected_driver_id IS NOT NULL) OR (progressive AND status = 'CANCELLED' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL)");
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
            entity.Property(a => a.UpdatedAt).HasColumnName("updated_at");
            entity.Property(a => a.StageNo).HasColumnName("stage_no").HasDefaultValue(0);
            entity.HasIndex(a => new { a.TripId, a.MatchingRound, a.DriverId }).IsUnique()
                .HasDatabaseName("UX_matching_attempts_round_driver");

            // One reservation identity maps to one attempt ever; a duplicate is always a defect.
            entity.HasIndex(a => a.ReservationId).IsUnique().HasDatabaseName(ReservationUniqueName);

            // Database-level backstop for the claim gate: at most one IN_FLIGHT, UNKNOWN or
            // RESERVED owner per (trip_id, matching_round). REJECTED rows are excluded so ordered
            // progression can continue. Transactional claim logic remains the primary gate.
            entity.HasIndex(a => new { a.TripId, a.MatchingRound })
                .IsUnique()
                .HasDatabaseName(RoundClaimIndexName)
                .HasFilter("status IN ('IN_FLIGHT', 'UNKNOWN', 'RESERVED')");

            // Same-service FK only; no Trip or Driver FK by design.
            entity.HasOne<MatchingRoundRecord>()
                .WithMany(r => r.Attempts)
                .HasForeignKey(a => new { a.TripId, a.MatchingRound })
                .HasConstraintName(AttemptRoundFkName)
                .OnDelete(DeleteBehavior.Cascade);

            // Ordinal is a dense 0-based position, never remapped. Version 0 is valid, so the
            // bound is >= 0. Status CHECK covers the full attempt vocabulary.
            entity.ToTable(t =>
            {
                t.HasCheckConstraint("CK_matching_attempts_ordinal_nonnegative", "ordinal >= 0");
                t.HasCheckConstraint("CK_matching_attempts_version_nonnegative", "observed_driver_version >= 0");
                t.HasCheckConstraint("CK_matching_attempts_stage", "stage_no BETWEEN 0 AND 2");
                t.HasCheckConstraint(AttemptStatusCheckW7Name, "status IN ('READY', 'IN_FLIGHT', 'UNKNOWN', 'RESERVED', 'REJECTED')");
            });
        });

        modelBuilder.Entity<MatchingInputRecord>(e =>
        {
            e.ToTable("matching_inputs");
            e.HasKey(x => new { x.TripId, x.MatchingRound });
            e.HasOne<MatchingRoundRecord>().WithOne().HasForeignKey<MatchingInputRecord>(x => new { x.TripId, x.MatchingRound });
            e.Property(x => x.PolicyJson).HasColumnType("jsonb");
            e.Property(x => x.BusinessFingerprint).HasMaxLength(64);
            e.Property(x => x.RescueAdmissionJson).HasColumnType("jsonb");
            e.Property(x => x.CorrelationId).HasMaxLength(256);
            e.Property(x => x.CausationId).HasMaxLength(256);
            e.ToTable(t => t.HasCheckConstraint("CK_matching_inputs_source", "\"SourceVersion\" >= 0 AND \"PickupLatitude\" BETWEEN -90 AND 90 AND \"PickupLongitude\" BETWEEN -180 AND 180"));
        });
        modelBuilder.Entity<MatchingReceiptRecord>(e =>
        {
            e.ToTable("matching_receipts");
            e.HasKey(x => x.MessageId);
            e.Property(x => x.MessageFingerprint).HasMaxLength(64);
            e.Property(x => x.Result).HasMaxLength(32);
            e.HasOne<MatchingInputRecord>().WithMany().HasForeignKey(x => new { x.TripId, x.MatchingRound });
        });
        modelBuilder.Entity<MatchingStageRecord>(e =>
        {
            e.ToTable("matching_stages");
            e.HasKey(x => new { x.TripId, x.MatchingRound, x.StageNo });
            e.HasOne<MatchingRoundRecord>().WithMany().HasForeignKey(x => new { x.TripId, x.MatchingRound });
            e.Property(x => x.Status).HasMaxLength(32);
            e.Property(x => x.PolicyJson).HasColumnType("jsonb");
            e.Property(x => x.SnapshotJson).HasColumnType("jsonb");
            e.ToTable(t =>
            {
                t.HasCheckConstraint("CK_matching_stages_bounds", "\"StageNo\" BETWEEN 0 AND 2 AND \"StartOrdinal\" >= 0 AND \"CandidateCount\" >= 0 AND \"OpenedRevision\" > 0");
                t.HasCheckConstraint("CK_matching_stages_status", "\"Status\" IN ('OPEN','EXHAUSTED','RESERVED')");
            });
        });
        modelBuilder.Entity<MatchingCancellationRecord>(e =>
        {
            e.ToTable("matching_cancellations");
            e.HasKey(x => new { x.TripId, x.MatchingRound });
            e.Property(x => x.TripId).HasColumnName("trip_id");
            e.Property(x => x.MatchingRound).HasColumnName("matching_round");
            e.Property(x => x.SourceVersion).HasColumnName("source_version");
            e.Property(x => x.Reason).HasColumnName("reason").HasMaxLength(128);
            e.Property(x => x.MessageId).HasColumnName("message_id");
            e.Property(x => x.ReceivedAt).HasColumnName("received_at");
            e.ToTable(t => t.HasCheckConstraint("CK_matching_cancellations_source",
                "matching_round >= 0 AND source_version >= 1"));
        });
        modelBuilder.Entity<MatchingOutboxRecord>(e =>
        {
            e.ToTable("matching_outbox");
            e.HasKey(x => x.MessageId);
            // A round owns multiple progress facts plus its terminal outcome; the outbox primary
            // key is the per-message identity.
            e.HasIndex(x => new { x.TripId, x.MatchingRound });
            e.HasOne<MatchingRoundRecord>().WithMany().HasForeignKey(x => new { x.TripId, x.MatchingRound });
            e.Property(x => x.EnvelopeJson).HasColumnType("jsonb");
            e.Property(x => x.MessageType).HasMaxLength(64);
            MatchingOutboxStore.ConfigureDelivery(e);
        });
    }
}

// Design-time factory for `dotnet ef`. The connection string is never opened during scaffolding;
// runtime configuration comes from ConnectionStrings:MatchingDatabase.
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
