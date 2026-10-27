using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddTripDriverOperations : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "trip_driver_operations",
                columns: table => new
                {
                    OperationId = table.Column<Guid>(type: "uuid", nullable: false),
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    DriverId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    ReservationId = table.Column<Guid>(type: "uuid", nullable: false),
                    Kind = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    CommandJson = table.Column<string>(type: "text", nullable: false),
                    ExpectedTripVersion = table.Column<long>(type: "bigint", nullable: false),
                    Status = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    Attempts = table.Column<int>(type: "integer", nullable: false),
                    NextAttemptAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    LastOutcome = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: true),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_driver_operations", x => new { x.Kind, x.OperationId });
                    table.ForeignKey(
                        name: "FK_trip_driver_operations_trips_TripId",
                        column: x => x.TripId,
                        principalTable: "trips",
                        principalColumn: "trip_id",
                        onDelete: ReferentialAction.Restrict);
                });

            migrationBuilder.CreateIndex(
                name: "IX_trip_driver_operations_Status_NextAttemptAt",
                table: "trip_driver_operations",
                columns: new[] { "Status", "NextAttemptAt" });

            migrationBuilder.CreateIndex(
                name: "IX_trip_driver_operations_TripId_Kind_ReservationId",
                table: "trip_driver_operations",
                columns: new[] { "TripId", "Kind", "ReservationId" },
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.Sql("LOCK TABLE trips IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE trip_driver_operations IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("DO $$ BEGIN IF EXISTS (SELECT 1 FROM trip_driver_operations) THEN RAISE EXCEPTION 'Retain durable Driver operations; disable dispatch instead of dropping recovery evidence'; END IF; END $$;");
            migrationBuilder.DropTable(
                name: "trip_driver_operations");
        }
    }
}
