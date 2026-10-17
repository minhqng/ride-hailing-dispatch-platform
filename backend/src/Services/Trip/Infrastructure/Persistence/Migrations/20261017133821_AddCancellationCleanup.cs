using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddCancellationCleanup : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "trip_cleanup_intents",
                columns: table => new
                {
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    Kind = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    Identity = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    DriverId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: true),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_cleanup_intents", x => new { x.TripId, x.Kind, x.Identity });
                    table.ForeignKey(
                        name: "FK_trip_cleanup_intents_trips_TripId",
                        column: x => x.TripId,
                        principalTable: "trips",
                        principalColumn: "trip_id",
                        onDelete: ReferentialAction.Restrict);
                });
            // Existing terminal records already retain exact lineage; make those
            // obligations visible too, without fabricating missing identities.
            migrationBuilder.Sql("""
                INSERT INTO trip_cleanup_intents ("TripId", "Kind", "Identity", "DriverId", "MatchingRound", "CreatedAt")
                SELECT trip_id, 'ReleaseReservation', reservation_id::text, assigned_driver_id, matching_round, updated_at
                FROM trips WHERE state IN ('CANCELLED', 'MATCH_FAILED')
                    AND reservation_id IS NOT NULL AND assigned_driver_id IS NOT NULL;
                INSERT INTO trip_cleanup_intents ("TripId", "Kind", "Identity", "DriverId", "MatchingRound", "CreatedAt")
                SELECT trip_id, 'VoidAuthorization', payment_operation_key, assigned_driver_id, matching_round, updated_at
                FROM trips WHERE state = 'CANCELLED' AND is_payment_authorized AND payment_operation_key IS NOT NULL;
                """);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "trip_cleanup_intents");
        }
    }
}
