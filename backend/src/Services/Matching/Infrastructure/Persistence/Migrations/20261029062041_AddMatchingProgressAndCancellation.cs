using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Matching.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddMatchingProgressAndCancellation : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds");

            migrationBuilder.DropIndex(
                name: "IX_matching_outbox_TripId_MatchingRound",
                table: "matching_outbox");

            migrationBuilder.CreateTable(
                name: "matching_cancellations",
                columns: table => new
                {
                    trip_id = table.Column<Guid>(type: "uuid", nullable: false),
                    matching_round = table.Column<int>(type: "integer", nullable: false),
                    source_version = table.Column<long>(type: "bigint", nullable: false),
                    reason = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    message_id = table.Column<Guid>(type: "uuid", nullable: false),
                    received_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_cancellations", x => new { x.trip_id, x.matching_round });
                    table.CheckConstraint("CK_matching_cancellations_source", "matching_round >= 0 AND source_version >= 1");
                });

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds",
                sql: "(status = 'PROCESSING' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'NO_DRIVER' AND current_stage = 2 AND result_identity IS NOT NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'RESERVED' AND result_identity IS NOT NULL AND winning_reservation_id IS NOT NULL AND selected_driver_id IS NOT NULL) OR (progressive AND status = 'CANCELLED' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL)");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds",
                sql: "status IN ('PROCESSING', 'RESERVED', 'NO_DRIVER', 'CANCELLED')");

            migrationBuilder.CreateIndex(
                name: "IX_matching_outbox_TripId_MatchingRound",
                table: "matching_outbox",
                columns: new[] { "TripId", "MatchingRound" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "matching_cancellations");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds");

            migrationBuilder.DropIndex(
                name: "IX_matching_outbox_TripId_MatchingRound",
                table: "matching_outbox");

            // The previous schema has no CANCELLED state and only one outbox
            // row per round. Remove the states it cannot represent before the
            // old constraints/index are restored.
            migrationBuilder.Sql("""
                DELETE FROM matching_receipts WHERE ("TripId", "MatchingRound") IN
                    (SELECT trip_id, matching_round FROM matching_rounds WHERE status = 'CANCELLED');
                DELETE FROM matching_outbox WHERE ("TripId", "MatchingRound") IN
                    (SELECT trip_id, matching_round FROM matching_rounds WHERE status = 'CANCELLED');
                DELETE FROM matching_attempts WHERE (trip_id, matching_round) IN
                    (SELECT trip_id, matching_round FROM matching_rounds WHERE status = 'CANCELLED');
                DELETE FROM matching_stages WHERE ("TripId", "MatchingRound") IN
                    (SELECT trip_id, matching_round FROM matching_rounds WHERE status = 'CANCELLED');
                DELETE FROM matching_inputs WHERE ("TripId", "MatchingRound") IN
                    (SELECT trip_id, matching_round FROM matching_rounds WHERE status = 'CANCELLED');
                DELETE FROM matching_rounds WHERE status = 'CANCELLED';
                DELETE FROM matching_outbox WHERE "MessageType" = 'MatchingProgressed';
                """);

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_result",
                table: "matching_rounds",
                sql: "(status = 'PROCESSING' AND result_identity IS NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'NO_DRIVER' AND current_stage = 2 AND result_identity IS NOT NULL AND winning_reservation_id IS NULL AND selected_driver_id IS NULL) OR (progressive AND status = 'RESERVED' AND result_identity IS NOT NULL AND winning_reservation_id IS NOT NULL AND selected_driver_id IS NOT NULL)");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_rounds_status_w5",
                table: "matching_rounds",
                sql: "status IN ('PROCESSING', 'RESERVED', 'NO_DRIVER')");

            migrationBuilder.CreateIndex(
                name: "IX_matching_outbox_TripId_MatchingRound",
                table: "matching_outbox",
                columns: new[] { "TripId", "MatchingRound" },
                unique: true);
        }
    }
}
