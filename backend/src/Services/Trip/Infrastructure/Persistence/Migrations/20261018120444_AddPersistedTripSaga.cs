using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddPersistedTripSaga : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<DateTime>(
                name: "ConfirmedAt",
                table: "trip_cleanup_intents",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.CreateTable(
                name: "trip_sagas",
                columns: table => new
                {
                    SagaId = table.Column<Guid>(type: "uuid", nullable: false),
                    TripId = table.Column<Guid>(type: "uuid", nullable: false),
                    CurrentStep = table.Column<string>(type: "text", nullable: false),
                    Status = table.Column<string>(type: "text", nullable: false),
                    StepVersion = table.Column<long>(type: "bigint", nullable: false),
                    PendingOperationKey = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: true),
                    DeadlineAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    FailureCode = table.Column<string>(type: "text", nullable: true),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    UpdatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    AuthorizationKey = table.Column<string>(type: "text", nullable: false),
                    CaptureKey = table.Column<string>(type: "text", nullable: true),
                    VoidKey = table.Column<string>(type: "text", nullable: true),
                    AuthorizationOperationId = table.Column<Guid>(type: "uuid", nullable: true),
                    CaptureOperationId = table.Column<Guid>(type: "uuid", nullable: true),
                    VoidOperationId = table.Column<Guid>(type: "uuid", nullable: true),
                    DriverId = table.Column<string>(type: "text", nullable: false),
                    ReservationId = table.Column<Guid>(type: "uuid", nullable: false),
                    MatchingRound = table.Column<int>(type: "integer", nullable: false),
                    CancelRequested = table.Column<bool>(type: "boolean", nullable: false),
                    AuthorizationResolved = table.Column<bool>(type: "boolean", nullable: false),
                    AuthorizationSucceeded = table.Column<bool>(type: "boolean", nullable: false),
                    CaptureResolved = table.Column<bool>(type: "boolean", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_sagas", x => x.SagaId);
                    table.ForeignKey(
                        name: "FK_trip_sagas_trips_TripId",
                        column: x => x.TripId,
                        principalTable: "trips",
                        principalColumn: "trip_id",
                        onDelete: ReferentialAction.Restrict);
                });

            migrationBuilder.CreateIndex(
                name: "IX_trip_sagas_Status_DeadlineAt",
                table: "trip_sagas",
                columns: new[] { "Status", "DeadlineAt" });

            migrationBuilder.CreateIndex(
                name: "IX_trip_sagas_TripId",
                table: "trip_sagas",
                column: "TripId",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "trip_sagas");

            migrationBuilder.DropColumn(
                name: "ConfirmedAt",
                table: "trip_cleanup_intents");
        }
    }
}
