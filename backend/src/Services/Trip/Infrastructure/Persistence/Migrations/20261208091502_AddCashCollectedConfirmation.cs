using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddCashCollectedConfirmation : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<DateTime>(
                name: "cash_collected_at",
                table: "trips",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "cash_collected_by",
                table: "trips",
                type: "text",
                nullable: true);

            // Historical attestations predate the columns. Backfill them from
            // the existing durable cash_collections fact so every read surface
            // derives cash collection from the same timestamp.
            migrationBuilder.Sql("""
                UPDATE trips AS t
                SET cash_collected_at = c.collected_at,
                    cash_collected_by = c.driver_id
                FROM cash_collections AS c
                WHERE c.trip_id = t.trip_id
                  AND t.cash_collected_at IS NULL;
                """);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "cash_collected_at",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "cash_collected_by",
                table: "trips");
        }
    }
}
