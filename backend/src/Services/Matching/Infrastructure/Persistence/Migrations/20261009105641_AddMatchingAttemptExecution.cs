using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Matching.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddMatchingAttemptExecution : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_attempts_status_w5",
                table: "matching_attempts");

            migrationBuilder.AddColumn<DateTime>(
                name: "updated_at",
                table: "matching_attempts",
                type: "timestamp with time zone",
                nullable: false,
                defaultValue: new DateTime(1, 1, 1, 0, 0, 0, 0, DateTimeKind.Unspecified));

            // W5/W7-Slice1 → U1 upgrade backfill: existing READY rows were
            // created with CreatedAt == UpdatedAt semantics (round pattern).
            // The scaffolded default (0001-01-01) is only a placeholder for
            // the NOT NULL add; immediately align it to the durable
            // created_at so upgrade preserves the ledger without inventing a
            // new instant. Unconditional (all rows present at migration time
            // are pre-U1 rows): fresh databases have zero rows so this is a
            // no-op there. Transactional (PostgreSQL migrations run in one
            // transaction), no identity/snapshot mutation.
            migrationBuilder.Sql(
                "UPDATE matching_attempts SET updated_at = created_at");

            migrationBuilder.CreateIndex(
                name: "UX_matching_attempts_round_claim",
                table: "matching_attempts",
                columns: new[] { "trip_id", "matching_round" },
                unique: true,
                filter: "status IN ('IN_FLIGHT', 'UNKNOWN', 'RESERVED')");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_attempts_status_w7",
                table: "matching_attempts",
                sql: "status IN ('READY', 'IN_FLIGHT', 'UNKNOWN', 'RESERVED', 'REJECTED')");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "UX_matching_attempts_round_claim",
                table: "matching_attempts");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_attempts_status_w7",
                table: "matching_attempts");

            migrationBuilder.DropColumn(
                name: "updated_at",
                table: "matching_attempts");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_attempts_status_w5",
                table: "matching_attempts",
                sql: "status IN ('READY')");
        }
    }
}
