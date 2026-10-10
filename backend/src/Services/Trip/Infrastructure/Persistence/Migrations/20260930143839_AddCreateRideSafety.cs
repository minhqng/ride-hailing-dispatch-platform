using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddCreateRideSafety : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "ride_create_keys",
                columns: table => new
                {
                    rider_id = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    idempotency_key = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    request_fingerprint = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    trip_id = table.Column<Guid>(type: "uuid", nullable: false),
                    created_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ride_create_keys", x => new { x.rider_id, x.idempotency_key });
                });

            migrationBuilder.CreateIndex(
                name: "ux_trips_rider_one_active",
                table: "trips",
                column: "rider_id",
                unique: true,
                filter: "state NOT IN ('COMPLETED', 'CANCELLED', 'MATCH_FAILED')");

            migrationBuilder.CreateIndex(
                name: "ux_ride_create_keys_trip",
                table: "ride_create_keys",
                column: "trip_id",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "ride_create_keys");

            migrationBuilder.DropIndex(
                name: "ux_trips_rider_one_active",
                table: "trips");
        }
    }
}
