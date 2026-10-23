using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations;

public partial class AddDriverTripLifecycle : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
            migrationBuilder.AddColumn<DateTime>(name: "started_at", table: "driver_reservation_history", type: "timestamp with time zone", nullable: true);
            migrationBuilder.AddColumn<int>(name: "version_at_start", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddColumn<int>(name: "start_expected_version", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddColumn<string>(name: "start_source", table: "driver_reservation_history", type: "character varying(128)", nullable: true, maxLength: 128);
            migrationBuilder.AddColumn<Guid>(name: "start_operation_id", table: "driver_reservation_history", type: "uuid", nullable: true);
            migrationBuilder.AddColumn<string>(name: "start_correlation_id", table: "driver_reservation_history", type: "text", nullable: true);
            migrationBuilder.AddColumn<string>(name: "start_causation_id", table: "driver_reservation_history", type: "text", nullable: true);
            migrationBuilder.AddColumn<bool>(name: "start_lineage_present", table: "driver_reservation_history", type: "boolean", nullable: true);
            migrationBuilder.AddColumn<int>(name: "start_lineage_round", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddColumn<DateTime>(name: "completed_at", table: "driver_reservation_history", type: "timestamp with time zone", nullable: true);
            migrationBuilder.AddColumn<int>(name: "version_at_completion", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddColumn<int>(name: "completion_expected_version", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddColumn<string>(name: "completion_source", table: "driver_reservation_history", type: "character varying(128)", nullable: true, maxLength: 128);
            migrationBuilder.AddColumn<Guid>(name: "completion_operation_id", table: "driver_reservation_history", type: "uuid", nullable: true);
            migrationBuilder.AddColumn<string>(name: "completion_correlation_id", table: "driver_reservation_history", type: "text", nullable: true);
            migrationBuilder.AddColumn<string>(name: "completion_causation_id", table: "driver_reservation_history", type: "text", nullable: true);
            migrationBuilder.AddColumn<bool>(name: "completion_lineage_present", table: "driver_reservation_history", type: "boolean", nullable: true);
            migrationBuilder.AddColumn<int>(name: "completion_lineage_round", table: "driver_reservation_history", type: "integer", nullable: true);
            migrationBuilder.AddCheckConstraint("CK_history_start_shape", "driver_reservation_history", "(started_at IS NULL AND version_at_start IS NULL AND start_expected_version IS NULL AND start_source IS NULL AND start_operation_id IS NULL AND start_correlation_id IS NULL AND start_causation_id IS NULL AND start_lineage_present IS NULL AND start_lineage_round IS NULL) OR (started_at IS NOT NULL AND version_at_start IS NOT NULL AND start_expected_version IS NOT NULL AND start_source IS NOT NULL AND start_operation_id IS NOT NULL AND start_lineage_present IS NOT NULL AND matching_round IS NOT NULL AND matching_round >= 0 AND start_expected_version >= 0 AND version_at_start = start_expected_version + 1 AND length(btrim(start_source)) > 0 AND start_operation_id <> '00000000-0000-0000-0000-000000000000'::uuid AND (start_lineage_round IS NULL OR start_lineage_round = matching_round) AND (start_lineage_present OR (start_lineage_round IS NULL AND start_correlation_id IS NULL AND start_causation_id IS NULL)))");
            migrationBuilder.AddCheckConstraint("CK_history_completion_shape", "driver_reservation_history", "(completed_at IS NULL AND version_at_completion IS NULL AND completion_expected_version IS NULL AND completion_source IS NULL AND completion_operation_id IS NULL AND completion_correlation_id IS NULL AND completion_causation_id IS NULL AND completion_lineage_present IS NULL AND completion_lineage_round IS NULL) OR (completed_at IS NOT NULL AND version_at_completion IS NOT NULL AND completion_expected_version IS NOT NULL AND completion_source IS NOT NULL AND completion_operation_id IS NOT NULL AND completion_lineage_present IS NOT NULL AND matching_round IS NOT NULL AND matching_round >= 0 AND completion_expected_version >= 0 AND version_at_completion = completion_expected_version + 1 AND length(btrim(completion_source)) > 0 AND completion_operation_id <> '00000000-0000-0000-0000-000000000000'::uuid AND (completion_lineage_round IS NULL OR completion_lineage_round = matching_round) AND (completion_lineage_present OR (completion_lineage_round IS NULL AND completion_correlation_id IS NULL AND completion_causation_id IS NULL)))");
            migrationBuilder.AddCheckConstraint("CK_history_lifecycle_order", "driver_reservation_history", "(started_at IS NULL OR (started_at >= reserved_at AND released_at IS NULL AND release_reason IS NULL)) AND (completed_at IS NULL OR (started_at IS NOT NULL AND completed_at >= started_at AND version_at_completion > version_at_start))");
            migrationBuilder.CreateIndex("UQ_history_start_operation", "driver_reservation_history", new[] { "start_source", "start_operation_id" }, unique: true, filter: "start_operation_id IS NOT NULL");
            migrationBuilder.CreateIndex("UQ_history_completion_operation", "driver_reservation_history", new[] { "completion_source", "completion_operation_id" }, unique: true, filter: "completion_operation_id IS NOT NULL");
            migrationBuilder.DropCheckConstraint("CK_driver_outbox_identity", "driver_outbox");
            migrationBuilder.AddCheckConstraint("CK_driver_outbox_identity", "driver_outbox", "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted')");
            migrationBuilder.DropCheckConstraint("CK_driver_outbox_reservation", "driver_outbox");
            migrationBuilder.AddCheckConstraint("CK_driver_outbox_reservation", "driver_outbox", "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
            migrationBuilder.Sql("LOCK TABLE drivers IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_reservation_history IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_outbox IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("DO $$ BEGIN IF EXISTS (SELECT 1 FROM driver_reservation_history WHERE started_at IS NOT NULL OR completed_at IS NOT NULL) OR EXISTS (SELECT 1 FROM driver_outbox WHERE \"MessageType\" IN ('DriverTripStarted','DriverTripCompleted')) THEN RAISE EXCEPTION 'Lifecycle evidence requires retained expanded schema'; END IF; END $$;");
            migrationBuilder.DropCheckConstraint("CK_driver_outbox_identity", "driver_outbox");
            migrationBuilder.AddCheckConstraint("CK_driver_outbox_identity", "driver_outbox", "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased')");
            migrationBuilder.DropCheckConstraint("CK_driver_outbox_reservation", "driver_outbox");
            migrationBuilder.AddCheckConstraint("CK_driver_outbox_reservation", "driver_outbox", "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
            migrationBuilder.DropCheckConstraint("CK_history_start_shape", "driver_reservation_history");
            migrationBuilder.DropCheckConstraint("CK_history_completion_shape", "driver_reservation_history");
            migrationBuilder.DropCheckConstraint("CK_history_lifecycle_order", "driver_reservation_history");
            migrationBuilder.DropIndex("UQ_history_start_operation", "driver_reservation_history");
            migrationBuilder.DropIndex("UQ_history_completion_operation", "driver_reservation_history");
            migrationBuilder.DropColumn("started_at", "driver_reservation_history");
            migrationBuilder.DropColumn("version_at_start", "driver_reservation_history");
            migrationBuilder.DropColumn("start_expected_version", "driver_reservation_history");
            migrationBuilder.DropColumn("start_source", "driver_reservation_history");
            migrationBuilder.DropColumn("start_operation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("start_correlation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("start_causation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("start_lineage_present", "driver_reservation_history");
            migrationBuilder.DropColumn("start_lineage_round", "driver_reservation_history");
            migrationBuilder.DropColumn("completed_at", "driver_reservation_history");
            migrationBuilder.DropColumn("version_at_completion", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_expected_version", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_source", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_operation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_correlation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_causation_id", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_lineage_present", "driver_reservation_history");
            migrationBuilder.DropColumn("completion_lineage_round", "driver_reservation_history");
    }
}
