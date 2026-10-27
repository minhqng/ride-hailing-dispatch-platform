using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AllowDriverAcceptedFact : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropCheckConstraint(
                name: "CK_driver_outbox_identity",
                table: "driver_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_driver_outbox_reservation",
                table: "driver_outbox");

            migrationBuilder.AddCheckConstraint(
                name: "CK_driver_outbox_identity",
                table: "driver_outbox",
                sql: "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted','DriverAccepted')");

            migrationBuilder.AddCheckConstraint(
                name: "CK_driver_outbox_reservation",
                table: "driver_outbox",
                sql: "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted','DriverAccepted')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            // Drain aggregate writers in their existing lock order, then use a
            // fresh READ COMMITTED snapshot before changing outbox constraints.
            migrationBuilder.Sql("LOCK TABLE drivers IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_reservation_history IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_outbox IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("DO $$ BEGIN IF EXISTS (SELECT 1 FROM driver_outbox WHERE \"MessageType\" = 'DriverAccepted') OR EXISTS (SELECT 1 FROM driver_runtime_operations WHERE \"Kind\" = 'Accept') THEN RAISE EXCEPTION 'Retain committed acceptance facts and receipts'; END IF; END $$;");
            migrationBuilder.DropCheckConstraint(
                name: "CK_driver_outbox_identity",
                table: "driver_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_driver_outbox_reservation",
                table: "driver_outbox");

            migrationBuilder.AddCheckConstraint(
                name: "CK_driver_outbox_identity",
                table: "driver_outbox",
                sql: "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted')");

            migrationBuilder.AddCheckConstraint(
                name: "CK_driver_outbox_reservation",
                table: "driver_outbox",
                sql: "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased','DriverTripStarted','DriverTripCompleted')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
        }
    }
}
