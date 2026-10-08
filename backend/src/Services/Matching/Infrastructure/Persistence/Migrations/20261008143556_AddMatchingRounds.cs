using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Matching.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddMatchingRounds : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "matching_rounds",
                columns: table => new
                {
                    trip_id = table.Column<Guid>(type: "uuid", nullable: false),
                    matching_round = table.Column<int>(type: "integer", nullable: false),
                    status = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    ranking_config_version = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    evaluated_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    radius_meters = table.Column<double>(type: "double precision", nullable: false),
                    candidate_budget = table.Column<int>(type: "integer", nullable: false),
                    freshness_threshold_seconds = table.Column<double>(type: "double precision", nullable: false),
                    required_capability = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: true),
                    snapshot = table.Column<string>(type: "jsonb", nullable: false),
                    created_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    updated_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_rounds", x => new { x.trip_id, x.matching_round });
                    table.CheckConstraint("CK_matching_rounds_round_nonnegative", "matching_round >= 0");
                    table.CheckConstraint("CK_matching_rounds_status_w5", "status IN ('PROCESSING')");
                });

            migrationBuilder.CreateTable(
                name: "matching_attempts",
                columns: table => new
                {
                    trip_id = table.Column<Guid>(type: "uuid", nullable: false),
                    matching_round = table.Column<int>(type: "integer", nullable: false),
                    ordinal = table.Column<int>(type: "integer", nullable: false),
                    driver_id = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    reservation_id = table.Column<Guid>(type: "uuid", nullable: false),
                    observed_driver_version = table.Column<int>(type: "integer", nullable: false),
                    status = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    created_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_matching_attempts", x => new { x.trip_id, x.matching_round, x.ordinal });
                    table.CheckConstraint("CK_matching_attempts_ordinal_nonnegative", "ordinal >= 0");
                    table.CheckConstraint("CK_matching_attempts_status_w5", "status IN ('READY')");
                    table.CheckConstraint("CK_matching_attempts_version_nonnegative", "observed_driver_version >= 0");
                    table.ForeignKey(
                        name: "FK_matching_attempts_round",
                        columns: x => new { x.trip_id, x.matching_round },
                        principalTable: "matching_rounds",
                        principalColumns: new[] { "trip_id", "matching_round" },
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "UQ_matching_attempts_reservation_id",
                table: "matching_attempts",
                column: "reservation_id",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "matching_attempts");

            migrationBuilder.DropTable(
                name: "matching_rounds");
        }
    }
}
