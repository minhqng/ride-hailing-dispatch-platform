using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddTripRating : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "trip_ratings",
                columns: table => new
                {
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    RiderId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    DriverId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    Stars = table.Column<int>(type: "integer", nullable: false),
                    TipMinor = table.Column<long>(type: "bigint", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_ratings", x => x.TripId);
                    table.ForeignKey(
                        name: "FK_trip_ratings_trips_TripId",
                        column: x => x.TripId,
                        principalTable: "trips",
                        principalColumn: "trip_id",
                        onDelete: ReferentialAction.Restrict);
                });

            migrationBuilder.CreateIndex(
                name: "IX_trip_ratings_DriverId_CreatedAt",
                table: "trip_ratings",
                columns: new[] { "DriverId", "CreatedAt" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "trip_ratings");
        }
    }
}
