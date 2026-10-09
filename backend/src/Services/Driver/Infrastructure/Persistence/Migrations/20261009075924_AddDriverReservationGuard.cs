using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverReservationGuard : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "drivers",
                columns: table => new
                {
                    driver_id = table.Column<string>(type: "text", nullable: false),
                    status = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    version = table.Column<int>(type: "integer", nullable: false),
                    reservation_id = table.Column<Guid>(type: "uuid", nullable: true),
                    reserved_trip_id = table.Column<Guid>(type: "uuid", nullable: true),
                    created_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    updated_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_drivers", x => x.driver_id);
                    table.CheckConstraint("CK_drivers_reserved_requires_identity", "status <> 'RESERVED' OR (reservation_id IS NOT NULL AND reserved_trip_id IS NOT NULL)");
                    table.CheckConstraint("CK_drivers_status_w6", "status IN ('OFFLINE', 'AVAILABLE', 'RESERVED', 'ON_TRIP')");
                    table.CheckConstraint("CK_drivers_version_nonnegative", "version >= 0");
                });

            migrationBuilder.CreateIndex(
                name: "IX_drivers_active_trip",
                table: "drivers",
                column: "reserved_trip_id",
                unique: true,
                filter: "reserved_trip_id IS NOT NULL AND status IN ('RESERVED', 'ON_TRIP')");

            migrationBuilder.CreateIndex(
                name: "UQ_drivers_reservation_id",
                table: "drivers",
                column: "reservation_id",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "drivers");
        }
    }
}
