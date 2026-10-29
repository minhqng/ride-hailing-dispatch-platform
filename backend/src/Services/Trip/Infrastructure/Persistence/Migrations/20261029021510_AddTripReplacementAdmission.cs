using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddTripReplacementAdmission : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "trip_replacement_admissions",
                columns: table => new
                {
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    SupersededMatchingRound = table.Column<int>(type: "integer", nullable: false),
                    NewMatchingRound = table.Column<int>(type: "integer", nullable: false),
                    DriverId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    ReservationId = table.Column<Guid>(type: "uuid", nullable: false),
                    SourceOperationId = table.Column<Guid>(type: "uuid", nullable: false),
                    TripVersion = table.Column<long>(type: "bigint", nullable: false),
                    AdmittedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    RevokedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    RevokedReason = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_replacement_admissions", x => x.TripId);
                    table.ForeignKey(
                        name: "FK_trip_replacement_admissions_trips_TripId",
                        column: x => x.TripId,
                        principalTable: "trips",
                        principalColumn: "trip_id",
                        onDelete: ReferentialAction.Restrict);
                });

            migrationBuilder.CreateIndex(
                name: "IX_trip_replacement_admissions_ReservationId",
                table: "trip_replacement_admissions",
                column: "ReservationId",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_trip_replacement_admissions_SourceOperationId",
                table: "trip_replacement_admissions",
                column: "SourceOperationId",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "trip_replacement_admissions");
        }
    }
}
