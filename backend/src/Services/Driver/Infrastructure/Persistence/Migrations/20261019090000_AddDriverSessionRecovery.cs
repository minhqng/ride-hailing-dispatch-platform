using Npgsql.EntityFrameworkCore.PostgreSQL.Metadata;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Driver.Infrastructure.Persistence.Migrations;

[DbContext(typeof(DriverDbContext))]
[Migration("20261019090000_AddDriverSessionRecovery")]
public sealed class AddDriverSessionRecovery : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<long>("session_epoch", "drivers", type: "bigint", nullable: false, defaultValue: 0L);
        migrationBuilder.AddColumn<long>("location_sequence_no", "drivers", type: "bigint", nullable: true);
        migrationBuilder.AddColumn<string>("location_message_id", "drivers", type: "text", nullable: true);
        migrationBuilder.AddColumn<DateTime>("location_captured_at", "drivers", type: "timestamp with time zone", nullable: true);
        migrationBuilder.AddColumn<double>("location_lat", "drivers", type: "double precision", nullable: true);
        migrationBuilder.AddColumn<double>("location_lon", "drivers", type: "double precision", nullable: true);
        migrationBuilder.AddColumn<double>("location_accuracy_meters", "drivers", type: "double precision", nullable: true);
        migrationBuilder.DropCheckConstraint("CK_drivers_lifecycle_fence_shape", "drivers");
        migrationBuilder.AddCheckConstraint("CK_drivers_lifecycle_fence_shape", "drivers",
            "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND lifecycle_message_id IS NULL AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL) OR " +
            "(lifecycle_session_id IS NOT NULL AND lifecycle_message_id IS NOT NULL AND lifecycle_captured_at IS NOT NULL AND " +
            "((lifecycle_sequence_no >= 0 AND lifecycle_command IN ('GO_ONLINE', 'GO_OFFLINE')) OR (lifecycle_sequence_no = -1 AND lifecycle_command = 'SESSION_RECOVERY')))");
        migrationBuilder.AddCheckConstraint("CK_drivers_session_epoch", "drivers", "session_epoch >= 0 AND (session_epoch = 0 OR lifecycle_session_id IS NOT NULL)");
        migrationBuilder.CreateTable("driver_session_recoveries", table => new
        {
            driver_id = table.Column<string>(type: "text", nullable: false),
            request_id = table.Column<Guid>(type: "uuid", nullable: false),
            expected_epoch = table.Column<long>(type: "bigint", nullable: false),
            expected_version = table.Column<int>(type: "integer", nullable: false),
            session_id = table.Column<string>(type: "text", nullable: false),
            epoch = table.Column<long>(type: "bigint", nullable: false)
        }, constraints: table =>
        {
            table.PrimaryKey("PK_driver_session_recoveries", x => new { x.driver_id, x.request_id });
            table.ForeignKey("FK_driver_session_recoveries_drivers_driver_id", x => x.driver_id, "drivers", "driver_id", onDelete: ReferentialAction.Restrict);
        });
        migrationBuilder.CreateIndex("IX_driver_session_recoveries_driver_id_epoch", "driver_session_recoveries", new[] { "driver_id", "epoch" }, unique: true);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        // Removing the authority fence would make delayed retired epochs valid
        // again. Never silently roll this migration back once recovery is used.
        migrationBuilder.Sql("DO $$ BEGIN IF EXISTS (SELECT 1 FROM drivers WHERE session_epoch > 0) THEN RAISE EXCEPTION 'Active session recovery epochs require an explicit fenced rollback'; END IF; END $$;");
        migrationBuilder.DropTable("driver_session_recoveries");
        migrationBuilder.DropCheckConstraint("CK_drivers_session_epoch", "drivers");
        migrationBuilder.DropCheckConstraint("CK_drivers_lifecycle_fence_shape", "drivers");
        migrationBuilder.AddCheckConstraint("CK_drivers_lifecycle_fence_shape", "drivers", "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND lifecycle_message_id IS NULL AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL) OR (lifecycle_session_id IS NOT NULL AND lifecycle_sequence_no >= 0 AND lifecycle_message_id IS NOT NULL AND lifecycle_captured_at IS NOT NULL AND lifecycle_command IN ('GO_ONLINE', 'GO_OFFLINE'))");
        migrationBuilder.DropColumn("session_epoch", "drivers");
        migrationBuilder.DropColumn("location_sequence_no", "drivers");
        migrationBuilder.DropColumn("location_message_id", "drivers");
        migrationBuilder.DropColumn("location_captured_at", "drivers");
        migrationBuilder.DropColumn("location_lat", "drivers");
        migrationBuilder.DropColumn("location_lon", "drivers");
        migrationBuilder.DropColumn("location_accuracy_meters", "drivers");
    }
        protected override void BuildTargetModel(ModelBuilder modelBuilder)
        {
#pragma warning disable 612, 618
            modelBuilder
                .HasAnnotation("ProductVersion", "10.0.12")
                .HasAnnotation("Relational:MaxIdentifierLength", 63);

            NpgsqlModelBuilderExtensions.UseIdentityByDefaultColumns(modelBuilder);

            modelBuilder.Entity("Driver.Infrastructure.Persistence.DriverRecord", b =>
                {
                    b.Property<string>("DriverId")
                        .HasColumnType("text")
                        .HasColumnName("driver_id");

                    b.Property<DateTime>("CreatedAt")
                        .HasColumnType("timestamp with time zone")
                        .HasColumnName("created_at");

                    b.Property<DateTime?>("LifecycleCapturedAt")
                        .HasColumnType("timestamp with time zone")
                        .HasColumnName("lifecycle_captured_at");

                    b.Property<string>("LifecycleCommand")
                        .HasMaxLength(16)
                        .HasColumnType("character varying(16)")
                        .HasColumnName("lifecycle_command");

                    b.Property<string>("LifecycleMessageId")
                        .HasColumnType("text")
                        .HasColumnName("lifecycle_message_id");

                    b.Property<long?>("LifecycleSequenceNo")
                        .HasColumnType("bigint")
                        .HasColumnName("lifecycle_sequence_no");

                    b.Property<string>("LifecycleSessionId")
                        .HasColumnType("text")
                        .HasColumnName("lifecycle_session_id");

                    b.Property<Guid?>("ReservationId")
                        .HasColumnType("uuid")
                        .HasColumnName("reservation_id");

                    b.Property<long>("SessionEpoch").ValueGeneratedOnAdd().HasColumnType("bigint").HasDefaultValue(0L).HasColumnName("session_epoch");
                    b.Property<long?>("LocationSequenceNo").HasColumnType("bigint").HasColumnName("location_sequence_no");
                    b.Property<string>("LocationMessageId").HasColumnType("text").HasColumnName("location_message_id");
                    b.Property<DateTime?>("LocationCapturedAt").HasColumnType("timestamp with time zone").HasColumnName("location_captured_at");
                    b.Property<double?>("LocationLat").HasColumnType("double precision").HasColumnName("location_lat");
                    b.Property<double?>("LocationLon").HasColumnType("double precision").HasColumnName("location_lon");
                    b.Property<double?>("LocationAccuracyMeters").HasColumnType("double precision").HasColumnName("location_accuracy_meters");

                    b.Property<Guid?>("ReservedTripId")
                        .HasColumnType("uuid")
                        .HasColumnName("reserved_trip_id");

                    b.Property<string>("Status")
                        .IsRequired()
                        .HasMaxLength(16)
                        .HasColumnType("character varying(16)")
                        .HasColumnName("status");

                    b.Property<DateTime>("UpdatedAt")
                        .HasColumnType("timestamp with time zone")
                        .HasColumnName("updated_at");

                    b.Property<int>("Version")
                        .HasColumnType("integer")
                        .HasColumnName("version");

                    b.HasKey("DriverId")
                        .HasName("PK_drivers");

                    b.HasIndex("ReservationId")
                        .IsUnique()
                        .HasDatabaseName("UQ_drivers_reservation_id");

                    b.HasIndex("ReservedTripId")
                        .IsUnique()
                        .HasDatabaseName("IX_drivers_active_trip")
                        .HasFilter("reserved_trip_id IS NOT NULL AND status IN ('RESERVED', 'ON_TRIP')");

                    b.ToTable("drivers", null, t =>
                        {
                            t.HasCheckConstraint("CK_drivers_reserved_requires_identity", "status <> 'RESERVED' OR (reservation_id IS NOT NULL AND reserved_trip_id IS NOT NULL)");

                            t.HasCheckConstraint("CK_drivers_lifecycle_fence_shape", "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND lifecycle_message_id IS NULL AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL) OR (lifecycle_session_id IS NOT NULL AND lifecycle_message_id IS NOT NULL AND lifecycle_captured_at IS NOT NULL AND ((lifecycle_sequence_no >= 0 AND lifecycle_command IN ('GO_ONLINE', 'GO_OFFLINE')) OR (lifecycle_sequence_no = -1 AND lifecycle_command = 'SESSION_RECOVERY')))");
                            t.HasCheckConstraint("CK_drivers_session_epoch", "session_epoch >= 0 AND (session_epoch = 0 OR lifecycle_session_id IS NOT NULL)");

                            t.HasCheckConstraint("CK_drivers_status_w6", "status IN ('OFFLINE', 'AVAILABLE', 'RESERVED', 'ON_TRIP')");

                            t.HasCheckConstraint("CK_drivers_version_nonnegative", "version >= 0");
                        });
                });

            modelBuilder.Entity("Driver.Infrastructure.Persistence.DriverReservationHistoryRecord", b =>
                {
                    b.Property<Guid>("ReservationId")
                        .ValueGeneratedOnAdd()
                        .HasColumnType("uuid")
                        .HasColumnName("reservation_id");

                    b.Property<string>("DriverId")
                        .IsRequired()
                        .HasColumnType("text")
                        .HasColumnName("driver_id");

                    b.Property<string>("ReleaseReason")
                        .HasMaxLength(16)
                        .HasColumnType("character varying(16)")
                        .HasColumnName("release_reason");

                    b.Property<DateTime?>("ReleasedAt")
                        .HasColumnType("timestamp with time zone")
                        .HasColumnName("released_at");

                    b.Property<DateTime>("ReservedAt")
                        .HasColumnType("timestamp with time zone")
                        .HasColumnName("reserved_at");

                    b.Property<Guid>("TripId")
                        .HasColumnType("uuid")
                        .HasColumnName("trip_id");

                    b.Property<int>("VersionAtReserve")
                        .HasColumnType("integer")
                        .HasColumnName("version_at_reserve");

                    b.HasKey("ReservationId")
                        .HasName("PK_driver_reservation_history");

                    b.HasIndex("DriverId")
                        .HasDatabaseName("IX_driver_reservation_history_driver");

                    b.ToTable("driver_reservation_history", null, t =>
                        {
                            t.HasCheckConstraint("CK_history_release_reason", "release_reason IS NULL OR release_reason IN ('released', 'rejected', 'expired', 'cancelled', 'rescue')");

                            t.HasCheckConstraint("CK_history_released_order", "released_at IS NULL OR released_at >= reserved_at");

                            t.HasCheckConstraint("CK_history_version_nonnegative", "version_at_reserve >= 0");
                        });
                });
            modelBuilder.Entity("Driver.Infrastructure.Persistence.DriverSessionRecoveryRecord", b =>
            {
                b.Property<string>("DriverId").HasColumnType("text").HasColumnName("driver_id");
                b.Property<Guid>("RequestId").HasColumnType("uuid").HasColumnName("request_id");
                b.Property<long>("ExpectedEpoch").HasColumnType("bigint").HasColumnName("expected_epoch");
                b.Property<int>("ExpectedVersion").HasColumnType("integer").HasColumnName("expected_version");
                b.Property<string>("SessionId").IsRequired().HasColumnType("text").HasColumnName("session_id");
                b.Property<long>("Epoch").HasColumnType("bigint").HasColumnName("epoch");
                b.HasKey("DriverId", "RequestId");
                b.HasIndex("DriverId", "Epoch").IsUnique();
                b.ToTable("driver_session_recoveries");
                b.HasOne("Driver.Infrastructure.Persistence.DriverRecord", null)
                    .WithMany().HasForeignKey("DriverId").OnDelete(DeleteBehavior.Restrict).IsRequired();
            });
#pragma warning restore 612, 618
        }
}
