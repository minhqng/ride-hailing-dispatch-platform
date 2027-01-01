using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverReservationHistory : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "driver_reservation_history",
                columns: table => new
                {
                    reservation_id = table.Column<Guid>(type: "uuid", nullable: false),
                    driver_id = table.Column<string>(type: "text", nullable: false),
                    trip_id = table.Column<Guid>(type: "uuid", nullable: false),
                    reserved_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    released_at = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    release_reason = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: true),
                    version_at_reserve = table.Column<int>(type: "integer", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_driver_reservation_history", x => x.reservation_id);
                    table.CheckConstraint("CK_history_release_reason", "release_reason IS NULL OR release_reason IN ('released', 'rejected', 'expired', 'cancelled', 'rescue')");
                    table.CheckConstraint("CK_history_released_order", "released_at IS NULL OR released_at >= reserved_at");
                    table.CheckConstraint("CK_history_version_nonnegative", "version_at_reserve >= 0");
                });

            migrationBuilder.CreateIndex(
                name: "IX_driver_reservation_history_driver",
                table: "driver_reservation_history",
                column: "driver_id");

            // Upgrade backfill: every currently-RESERVED row already carries
            // (R, T, v). Before this migration the only production mutation
            // of a drivers row is ReserveDriverService.PersistReservationAsync,
            // which sets updated_at to the reserve commit instant — so for
            // rows reserved through that production API, updated_at
            // coincides with the reserve. This is therefore a
            // migration-observed timestamp, not an invented historical
            // instant; rows seeded directly as RESERVED carry their seed
            // instant with the same honesty. Explicit, bounded (RESERVED rows
            // only), transactional (migrations run in one transaction on
            // PostgreSQL), no fabricated RELEASED rows: the earlier production
            // API could never release, so backfilled rows are always active.
            migrationBuilder.Sql(
                "INSERT INTO driver_reservation_history " +
                "(reservation_id, driver_id, trip_id, reserved_at, released_at, release_reason, version_at_reserve) " +
                "SELECT reservation_id, driver_id, reserved_trip_id, updated_at, NULL, NULL, version " +
                "FROM drivers " +
                "WHERE status = 'RESERVED' AND reservation_id IS NOT NULL AND reserved_trip_id IS NOT NULL");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "driver_reservation_history");
        }
    }
}
