using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddRideRescue : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "IX_trip_sagas_TripId",
                table: "trip_sagas");

            migrationBuilder.AddColumn<DateTime>(
                name: "pickup_context_revoked_at",
                table: "trips",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<int>(
                name: "rescue_count",
                table: "trips",
                type: "integer",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.AddColumn<bool>(
                name: "RescueRequested",
                table: "trip_sagas",
                type: "boolean",
                nullable: false,
                defaultValue: false);

            migrationBuilder.CreateIndex(
                name: "IX_trip_sagas_TripId_MatchingRound",
                table: "trip_sagas",
                columns: new[] { "TripId", "MatchingRound" },
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "IX_trip_sagas_TripId_MatchingRound",
                table: "trip_sagas");

            migrationBuilder.DropColumn(
                name: "pickup_context_revoked_at",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "rescue_count",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "RescueRequested",
                table: "trip_sagas");

            migrationBuilder.CreateIndex(
                name: "IX_trip_sagas_TripId",
                table: "trip_sagas",
                column: "TripId",
                unique: true);
        }
    }
}
