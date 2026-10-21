using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Matching.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddProgressiveMatching : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds");

            migrationBuilder.AddColumn<bool>(
                name: "cancel_requested",
                table: "matching_rounds",
                type: "boolean",
                nullable: false,
                defaultValue: false);

            migrationBuilder.AddColumn<long>(
                name: "cancellation_source_version",
                table: "matching_rounds",
                type: "bigint",
                nullable: true);

            migrationBuilder.AddColumn<int>(
                name: "current_stage",
                table: "matching_rounds",
                type: "integer",
                nullable: false,
                defaultValue: -1);

            migrationBuilder.AddColumn<bool>(
                name: "progressive",
                table: "matching_rounds",
                type: "boolean",
                nullable: false,
                defaultValue: false);

            migrationBuilder.AddColumn<Guid>(
                name: "result_identity",
                table: "matching_rounds",
                type: "uuid",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "selected_driver_id",
                table: "matching_rounds",
                type: "character varying(128)",
                maxLength: 128,
                nullable: true);

            migrationBuilder.AddColumn<Guid>(
                name: "winning_reservation_id",
                table: "matching_rounds",
                type: "uuid",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "workflow_revision",
                table: "matching_rounds",
                type: "bigint",
                nullable: false,
                defaultValue: 0L);

            migrationBuilder.AddColumn<int>(
                name: "stage_no",
                table: "matching_attempts",
                type: "integer",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.CreateTable(
                name: "matching_inputs",
                columns: table => new
                {
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    PickupLatitude = table.Column<double>(type: "double precision", nullable: false),
                    PickupLongitude = table.Column<double>(type: "double precision", nullable: false),
                    SourceVersion = table.Column<long>(type: "bigint", nullable: false),
                    MessageId = table.Column<Guid>(type: "uuid", nullable: false),
                    CorrelationId = table.Column<string>(type: "character varying(256)", maxLength: 256, nullable: false),
                    CausationId = table.Column<string>(type: "character varying(256)", maxLength: 256, nullable: false),
                    BusinessFingerprint = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    PolicyJson = table.Column<string>(type: "jsonb", nullable: false),
                    AcceptedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_inputs", x => new { x.TripId, x.MatchingRound });
                    table.CheckConstraint("CK_matching_inputs_source", "\"SourceVersion\" >= 0 AND \"PickupLatitude\" BETWEEN -90 AND 90 AND \"PickupLongitude\" BETWEEN -180 AND 180");
                    table.ForeignKey(
                        name: "FK_matching_inputs_matching_rounds_TripId_MatchingRound",
                        columns: x => new { x.TripId, x.MatchingRound },
                        principalTable: "matching_rounds",
                        principalColumns: new[] { "trip_id", "matching_round" },
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateTable(
                name: "matching_outbox",
                columns: table => new
                {
                    MessageId = table.Column<Guid>(type: "uuid", nullable: false),
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    MessageType = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    EnvelopeJson = table.Column<string>(type: "jsonb", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_outbox", x => x.MessageId);
                    table.ForeignKey(
                        name: "FK_matching_outbox_matching_rounds_TripId_MatchingRound",
                        columns: x => new { x.TripId, x.MatchingRound },
                        principalTable: "matching_rounds",
                        principalColumns: new[] { "trip_id", "matching_round" },
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateTable(
                name: "matching_stages",
                columns: table => new
                {
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    StageNo = table.Column<int>(type: "integer", nullable: false),
                    Status = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    StartOrdinal = table.Column<int>(type: "integer", nullable: false),
                    CandidateCount = table.Column<int>(type: "integer", nullable: false),
                    PolicyJson = table.Column<string>(type: "jsonb", nullable: false),
                    SnapshotJson = table.Column<string>(type: "jsonb", nullable: false),
                    EvaluatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    UpdatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    OpenedRevision = table.Column<long>(type: "bigint", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_stages", x => new { x.TripId, x.MatchingRound, x.StageNo });
                    table.CheckConstraint("CK_matching_stages_bounds", "\"StageNo\" BETWEEN 0 AND 2 AND \"StartOrdinal\" >= 0 AND \"CandidateCount\" >= 0 AND \"OpenedRevision\" > 0");
                    table.CheckConstraint("CK_matching_stages_status", "\"Status\" IN ('OPEN','EXHAUSTED','RESERVED')");
                    table.ForeignKey(
                        name: "FK_matching_stages_matching_rounds_TripId_MatchingRound",
                        columns: x => new { x.TripId, x.MatchingRound },
                        principalTable: "matching_rounds",
                        principalColumns: new[] { "trip_id", "matching_round" },
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateTable(
                name: "matching_receipts",
                columns: table => new
                {
                    MessageId = table.Column<Guid>(type: "uuid", nullable: false),
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    MessageFingerprint = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    Result = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    AcceptedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_receipts", x => x.MessageId);
                    table.ForeignKey(
                        name: "FK_matching_receipts_matching_inputs_TripId_MatchingRound",
                        columns: x => new { x.TripId, x.MatchingRound },
                        principalTable: "matching_inputs",
                        principalColumns: new[] { "TripId", "MatchingRound" },
                        onDelete: ReferentialAction.Cascade);
                });

            // Intake claims the receipt before inserting the logical input;
            // both must exist together at commit, never as separate effects.
            migrationBuilder.Sql("""
                ALTER TABLE matching_receipts
                ALTER CONSTRAINT "FK_matching_receipts_matching_inputs_TripId_MatchingRound"
                DEFERRABLE INITIALLY DEFERRED;
                """);

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds",
                sql: "(status = 'PROCESSING' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'NO_DRIVER' AND current_stage = 2 AND result_identity IS NOT NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'RESERVED' AND result_identity IS NOT NULL AND winning_reservation_id IS NOT NULL AND selected_driver_id IS NOT NULL)");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds",
                sql: "status IN ('PROCESSING', 'RESERVED', 'NO_DRIVER')");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_workflow",
                table: "matching_rounds",
                sql: "current_stage BETWEEN -1 AND 2 AND workflow_revision >= 0 AND (progressive OR (status = 'PROCESSING' AND current_stage = -1))");

            migrationBuilder.CreateIndex(
                name: "UX_matching_attempts_round_driver",
                table: "matching_attempts",
                columns: new[] { "trip_id", "matching_round", "driver_id" },
                unique: true);

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_attempts_stage",
                table: "matching_attempts",
                sql: "stage_no BETWEEN 0 AND 2");

            migrationBuilder.CreateIndex(
                name: "IX_matching_outbox_TripId_MatchingRound",
                table: "matching_outbox",
                columns: new[] { "TripId", "MatchingRound" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_matching_receipts_TripId_MatchingRound",
                table: "matching_receipts",
                columns: new[] { "TripId", "MatchingRound" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            // Hold the same fence across the check and schema removal. Never
            // erase accepted input, cancellation, stage or outgoing evidence.
            migrationBuilder.Sql("""
                LOCK TABLE matching_rounds, matching_inputs, matching_receipts, matching_stages, matching_outbox IN ACCESS EXCLUSIVE MODE;
                DO $$ BEGIN
                    IF EXISTS (SELECT 1 FROM matching_rounds WHERE progressive)
                       OR EXISTS (SELECT 1 FROM matching_inputs)
                       OR EXISTS (SELECT 1 FROM matching_receipts)
                       OR EXISTS (SELECT 1 FROM matching_stages)
                       OR EXISTS (SELECT 1 FROM matching_outbox)
                       OR EXISTS (SELECT 1 FROM matching_attempts WHERE stage_no <> 0)
                    THEN RAISE EXCEPTION 'Progressive matching evidence exists; disable execution and retain schema instead of destructive rollback';
                    END IF;
                END $$;
                """);
            migrationBuilder.DropTable(
                name: "matching_outbox");

            migrationBuilder.DropTable(
                name: "matching_receipts");

            migrationBuilder.DropTable(
                name: "matching_stages");

            migrationBuilder.DropTable(
                name: "matching_inputs");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_workflow",
                table: "matching_rounds");

            migrationBuilder.DropIndex(
                name: "UX_matching_attempts_round_driver",
                table: "matching_attempts");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_attempts_stage",
                table: "matching_attempts");

            migrationBuilder.DropColumn(
                name: "cancel_requested",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "cancellation_source_version",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "current_stage",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "progressive",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "result_identity",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "selected_driver_id",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "winning_reservation_id",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "workflow_revision",
                table: "matching_rounds");

            migrationBuilder.DropColumn(
                name: "stage_no",
                table: "matching_attempts");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds",
                sql: "status IN ('PROCESSING')");
        }
    }
}
