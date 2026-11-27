using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Driver.Infrastructure.Persistence;

// Driver-owned state, reservation history, session recovery and local outgoing
// intents in driver_db. Cross-service writes are forbidden (docs/01 §2.4);
// Matching progress and Trip state are reached through explicit contracts,
// never through this context.
public sealed class DriverDbContext : DbContext
{
    public const string ConnectionStringName = "DriverDatabase";

    // Physical constraint/index names. The application service narrows
    // PostgreSQL 23505 handling to exactly one name each: reservation
    // identity vs active-trip ownership. Any other unique violation stays
    // loud.
    public const string DriversPkName = "PK_drivers";
    public const string ReservationUniqueName = "UQ_drivers_reservation_id";
    public const string ActiveTripIndexName = "IX_drivers_active_trip";

    // W7 Slice 1 durable reservation history (B-W07-01…B-W07-03). The PK is
    // the cross-generation identity arbiter; the driver index serves
    // driver-side replay/lookup probes. No FK by design (see
    // DriverReservationHistoryRecord): history is the immutable identity
    // authority, independent of driver-row lifecycle.
    public const string HistoryTableName = "driver_reservation_history";
    public const string HistoryPkName = "PK_driver_reservation_history";
    public const string HistoryDriverIndexName = "IX_driver_reservation_history_driver";

    public DriverDbContext(DbContextOptions<DriverDbContext> options)
        : base(options)
    {
    }

    public DbSet<DriverOutboxRecord> Outbox => Set<DriverOutboxRecord>();
    public DbSet<DriverRuntimeOperation> RuntimeOperations => Set<DriverRuntimeOperation>();

    public DbSet<DriverRecord> Drivers => Set<DriverRecord>();
    public DbSet<DriverSessionRecoveryRecord> SessionRecoveries => Set<DriverSessionRecoveryRecord>();

    public DbSet<DriverReservationHistoryRecord> ReservationHistory => Set<DriverReservationHistoryRecord>();

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<DriverRuntimeOperation>(e =>
        {
            e.ToTable("driver_runtime_operations");
            e.HasKey(x => new { x.Kind, x.OperationId });
            e.Property(x => x.CommandJson).IsRequired();
            e.Property(x => x.Kind).HasMaxLength(16);
            e.Property(x => x.DriverId).HasMaxLength(128);
            e.HasIndex(x => x.ReservationId).IsUnique().HasFilter("\"Kind\" = 'Accept'");
        });
        modelBuilder.Entity<DriverOutboxRecord>(e =>
        {
            e.ToTable("driver_outbox");
            e.HasKey(x => x.MessageId);
            e.HasIndex(x => new { x.DriverId, x.AggregateVersion, x.MessageType }).IsUnique();
            e.HasIndex(x => new { x.ReservationId, x.MessageType }).IsUnique().HasFilter("\"ReservationId\" IS NOT NULL");
            e.Property(x => x.EnvelopeJson).HasColumnType("jsonb");
            e.Property(x => x.MessageType).HasMaxLength(64);
            e.ToTable(t =>
            {
                t.HasCheckConstraint("CK_driver_outbox_identity", "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted','DriverAccepted')");
                t.HasCheckConstraint("CK_driver_outbox_reservation", "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted','DriverAccepted')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
                t.HasCheckConstraint("CK_driver_outbox_round", "\"MatchingRound\" IS NULL OR \"MatchingRound\" >= 0");
            });
            DriverOutboxStore.ConfigureDelivery(e);
        });
        modelBuilder.Entity<DriverRecord>(entity =>
        {
            entity.ToTable("drivers");
            entity.HasKey(r => r.DriverId).HasName(DriversPkName);
            entity.Property(r => r.DriverId).HasColumnName("driver_id");
            entity.Property(r => r.Status).HasColumnName("status").IsRequired().HasMaxLength(16);
            entity.Property(r => r.Version).HasColumnName("version");
            entity.Property(r => r.ReservationId).HasColumnName("reservation_id");
            entity.Property(r => r.ReservedTripId).HasColumnName("reserved_trip_id");
            entity.Property(r => r.CreatedAt).HasColumnName("created_at");
            entity.Property(r => r.UpdatedAt).HasColumnName("updated_at");
            entity.Property(r => r.DisplayName).HasColumnName("display_name").HasMaxLength(100);
            entity.Property(r => r.VehicleModel).HasColumnName("vehicle_model").HasMaxLength(80);
            entity.Property(r => r.VehicleColor).HasColumnName("vehicle_color").HasMaxLength(40);
            entity.Property(r => r.VehiclePlate).HasColumnName("vehicle_plate").HasMaxLength(24);
            entity.Property(r => r.LifecycleSessionId).HasColumnName("lifecycle_session_id");
            entity.Property(r => r.LifecycleSequenceNo).HasColumnName("lifecycle_sequence_no");
            entity.Property(r => r.LifecycleMessageId).HasColumnName("lifecycle_message_id");
            entity.Property(r => r.LifecycleCapturedAt).HasColumnName("lifecycle_captured_at");
            entity.Property(r => r.LifecycleCommand).HasColumnName("lifecycle_command").HasMaxLength(16);
            entity.Property(r => r.SessionEpoch).HasColumnName("session_epoch").HasDefaultValue(0L);
            entity.Property(r => r.LocationSequenceNo).HasColumnName("location_sequence_no");
            entity.Property(r => r.LocationMessageId).HasColumnName("location_message_id");
            entity.Property(r => r.LocationCapturedAt).HasColumnName("location_captured_at");
            entity.Property(r => r.LocationLat).HasColumnName("location_lat");
            entity.Property(r => r.LocationLon).HasColumnName("location_lon");
            entity.Property(r => r.LocationAccuracyMeters).HasColumnName("location_accuracy_meters");

            // One reservation identity owns at most one driver row
            // (docs/01 §1.3 rule 2, RHI-001 fencing input). NULLs are
            // unaffected: many non-reserved rows carry NULL.
            entity.HasIndex(r => r.ReservationId).IsUnique().HasDatabaseName(ReservationUniqueName);

            // One active trip is owned by at most one driver
            // (RHI-003 driver-side defense; 05B B-W06-04). Partial: only rows
            // that actively own a trip participate. ON_TRIP is included
            // because the canonical lifecycle (01 §3.1) keeps the assignment
            // across RESERVED → ON_TRIP; W6 never writes ON_TRIP rows, so the
            // predicate is future-proof without affecting W6 behavior.
            // NOTE: EF Core cannot express a filtered unique constraint via
            // HasIndex alone with a CHECK-style predicate portably here, so
            // the partial predicate is applied in the generated migration.
            entity.HasIndex(r => r.ReservedTripId)
                .IsUnique()
                .HasDatabaseName(ActiveTripIndexName)
                .HasFilter("reserved_trip_id IS NOT NULL AND status IN ('RESERVED', 'ON_TRIP')");

            entity.ToTable(t =>
            {
                t.HasCheckConstraint("CK_drivers_version_nonnegative", "version >= 0");
                t.HasCheckConstraint(
                    "CK_drivers_status_w6",
                    "status IN ('OFFLINE', 'AVAILABLE', 'RESERVED', 'ON_TRIP')");
                // A RESERVED row without identity is a defect, never a legal
                // reservation. Non-RESERVED rows may carry NULL identity
                // (future ON_TRIP keeps its assignment; no NULL-forcing rule
                // is imposed without reconciling that lifecycle).
                t.HasCheckConstraint(
                    "CK_drivers_reserved_requires_identity",
                    "status <> 'RESERVED' OR (reservation_id IS NOT NULL AND reserved_trip_id IS NOT NULL)");
                t.HasCheckConstraint(
                    "CK_drivers_lifecycle_fence_shape",
                    "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND " +
                    "lifecycle_message_id IS NULL AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL) OR " +
                    "(lifecycle_session_id IS NOT NULL AND " +
                    "lifecycle_message_id IS NOT NULL AND lifecycle_captured_at IS NOT NULL AND " +
                    "((lifecycle_sequence_no >= 0 AND lifecycle_command IN ('GO_ONLINE', 'GO_OFFLINE')) OR " +
                    "(lifecycle_sequence_no = -1 AND lifecycle_command = 'SESSION_RECOVERY')))");
                t.HasCheckConstraint("CK_drivers_session_epoch", "session_epoch >= 0 AND (session_epoch = 0 OR lifecycle_session_id IS NOT NULL)");
            });
        });

        modelBuilder.Entity<DriverSessionRecoveryRecord>(entity =>
        {
            entity.ToTable("driver_session_recoveries");
            entity.HasKey(r => new { r.DriverId, r.RequestId });
            entity.Property(r => r.DriverId).HasColumnName("driver_id");
            entity.Property(r => r.RequestId).HasColumnName("request_id");
            entity.Property(r => r.ExpectedEpoch).HasColumnName("expected_epoch");
            entity.Property(r => r.ExpectedVersion).HasColumnName("expected_version");
            entity.Property(r => r.SessionId).HasColumnName("session_id");
            entity.Property(r => r.Epoch).HasColumnName("epoch");
            entity.HasIndex(r => new { r.DriverId, r.Epoch }).IsUnique();
            entity.HasOne<DriverRecord>().WithMany().HasForeignKey(r => r.DriverId).OnDelete(DeleteBehavior.Restrict);
        });

        modelBuilder.Entity<DriverReservationHistoryRecord>(entity =>
        {
            entity.ToTable(HistoryTableName);
            entity.HasKey(r => r.ReservationId).HasName(HistoryPkName);
            entity.Property(r => r.ReservationId).HasColumnName("reservation_id");
            entity.Property(r => r.DriverId).HasColumnName("driver_id").IsRequired();
            entity.Property(r => r.TripId).HasColumnName("trip_id");
            entity.Property(r => r.ReservedAt).HasColumnName("reserved_at");
            entity.Property(r => r.ReleasedAt).HasColumnName("released_at");
            entity.Property(r => r.ReleaseReason).HasColumnName("release_reason").HasMaxLength(16);
            entity.Property(r => r.VersionAtReserve).HasColumnName("version_at_reserve");
            entity.Property(r => r.MatchingRound).HasColumnName("matching_round");
            entity.Property(r => r.CorrelationId).HasColumnName("correlation_id");
            entity.Property(r => r.CausationId).HasColumnName("causation_id");

            entity.Property(r => r.StartedAt).HasColumnName("started_at");
            entity.Property(r => r.VersionAtStart).HasColumnName("version_at_start");
            entity.Property(r => r.StartExpectedVersion).HasColumnName("start_expected_version");
            entity.Property(r => r.StartSource).HasColumnName("start_source").HasMaxLength(128);
            entity.Property(r => r.StartOperationId).HasColumnName("start_operation_id");
            entity.Property(r => r.StartCorrelationId).HasColumnName("start_correlation_id");
            entity.Property(r => r.StartCausationId).HasColumnName("start_causation_id");
            entity.Property(r => r.StartLineagePresent).HasColumnName("start_lineage_present");
            entity.Property(r => r.StartLineageRound).HasColumnName("start_lineage_round");
            entity.Property(r => r.CompletedAt).HasColumnName("completed_at");
            entity.Property(r => r.VersionAtCompletion).HasColumnName("version_at_completion");
            entity.Property(r => r.CompletionExpectedVersion).HasColumnName("completion_expected_version");
            entity.Property(r => r.CompletionSource).HasColumnName("completion_source").HasMaxLength(128);
            entity.Property(r => r.CompletionOperationId).HasColumnName("completion_operation_id");
            entity.Property(r => r.CompletionCorrelationId).HasColumnName("completion_correlation_id");
            entity.Property(r => r.CompletionCausationId).HasColumnName("completion_causation_id");
            entity.Property(r => r.CompletionLineagePresent).HasColumnName("completion_lineage_present");
            entity.Property(r => r.CompletionLineageRound).HasColumnName("completion_lineage_round");
            entity.HasIndex(r => new { r.StartSource, r.StartOperationId }).IsUnique().HasDatabaseName("UQ_history_start_operation").HasFilter("start_operation_id IS NOT NULL");
            entity.HasIndex(r => new { r.CompletionSource, r.CompletionOperationId }).IsUnique().HasDatabaseName("UQ_history_completion_operation").HasFilter("completion_operation_id IS NOT NULL");

            // Driver-side replay/lookup probe. Routine outcome queries use
            // the reservation_id PK; this index exists only for justified
            // driver-scoped diagnostics — never a full-history scan.
            entity.HasIndex(r => r.DriverId).HasDatabaseName(HistoryDriverIndexName);

            entity.ToTable(t =>
            {
                t.HasCheckConstraint(
                    "CK_history_version_nonnegative", "version_at_reserve >= 0");
                t.HasCheckConstraint("CK_history_start_shape", "(started_at IS NULL AND version_at_start IS NULL AND start_expected_version IS NULL AND start_source IS NULL AND start_operation_id IS NULL AND start_correlation_id IS NULL AND start_causation_id IS NULL AND start_lineage_present IS NULL AND start_lineage_round IS NULL) OR (started_at IS NOT NULL AND version_at_start IS NOT NULL AND start_expected_version IS NOT NULL AND start_source IS NOT NULL AND start_operation_id IS NOT NULL AND start_lineage_present IS NOT NULL AND matching_round IS NOT NULL AND matching_round >= 0 AND start_expected_version >= 0 AND version_at_start = start_expected_version + 1 AND length(btrim(start_source)) > 0 AND start_operation_id <> '00000000-0000-0000-0000-000000000000'::uuid AND (start_lineage_round IS NULL OR start_lineage_round = matching_round) AND (start_lineage_present OR (start_lineage_round IS NULL AND start_correlation_id IS NULL AND start_causation_id IS NULL)))");
                t.HasCheckConstraint("CK_history_completion_shape", "(completed_at IS NULL AND version_at_completion IS NULL AND completion_expected_version IS NULL AND completion_source IS NULL AND completion_operation_id IS NULL AND completion_correlation_id IS NULL AND completion_causation_id IS NULL AND completion_lineage_present IS NULL AND completion_lineage_round IS NULL) OR (completed_at IS NOT NULL AND version_at_completion IS NOT NULL AND completion_expected_version IS NOT NULL AND completion_source IS NOT NULL AND completion_operation_id IS NOT NULL AND completion_lineage_present IS NOT NULL AND matching_round IS NOT NULL AND matching_round >= 0 AND completion_expected_version >= 0 AND version_at_completion = completion_expected_version + 1 AND length(btrim(completion_source)) > 0 AND completion_operation_id <> '00000000-0000-0000-0000-000000000000'::uuid AND (completion_lineage_round IS NULL OR completion_lineage_round = matching_round) AND (completion_lineage_present OR (completion_lineage_round IS NULL AND completion_correlation_id IS NULL AND completion_causation_id IS NULL)))");
                t.HasCheckConstraint("CK_history_lifecycle_order", "(started_at IS NULL OR (started_at >= reserved_at AND released_at IS NULL AND release_reason IS NULL)) AND (completed_at IS NULL OR (started_at IS NOT NULL AND completed_at >= started_at AND version_at_completion > version_at_start))");
                t.HasCheckConstraint(
                    "CK_history_release_reason", DriverHistoryReasons.CheckPredicate);
                t.HasCheckConstraint(
                    "CK_history_released_order",
                    "released_at IS NULL OR released_at >= reserved_at");
            });
        });
    }
}

// Design-time factory for reproducible `dotnet ef` migrations. The connection
// string is never opened during scaffolding (model building only); runtime
// configuration comes from ConnectionStrings:DriverDatabase.
public sealed class DriverDbContextFactory : IDesignTimeDbContextFactory<DriverDbContext>
{
    public DriverDbContext CreateDbContext(string[] args)
    {
        var options = new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql("Host=localhost;Database=driver_db;Username=driver_app;Password=design-time-only")
            .Options;

        return new DriverDbContext(options);
    }
}
