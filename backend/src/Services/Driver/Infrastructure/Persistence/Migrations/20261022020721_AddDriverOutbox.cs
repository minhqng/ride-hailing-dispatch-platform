using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverOutbox : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "causation_id",
                table: "driver_reservation_history",
                type: "text",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "correlation_id",
                table: "driver_reservation_history",
                type: "text",
                nullable: true);

            migrationBuilder.AddColumn<int>(
                name: "matching_round",
                table: "driver_reservation_history",
                type: "integer",
                nullable: true);

            migrationBuilder.CreateTable(
                name: "driver_outbox",
                columns: table => new
                {
                    MessageId = table.Column<Guid>(type: "uuid", nullable: false),
                    DriverId = table.Column<string>(type: "text", nullable: false),
                    AggregateVersion = table.Column<int>(type: "integer", nullable: false),
                    MessageType = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    SchemaVersion = table.Column<int>(type: "integer", nullable: false),
                    EnvelopeJson = table.Column<string>(type: "jsonb", nullable: false),
                    OccurredAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    CorrelationId = table.Column<string>(type: "text", nullable: true),
                    CausationId = table.Column<string>(type: "text", nullable: true),
                    TripId = table.Column<Guid>(type: "uuid", nullable: true),
                    ReservationId = table.Column<Guid>(type: "uuid", nullable: true),
                    MatchingRound = table.Column<int>(type: "integer", nullable: true),
                    DeliveryState = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false, defaultValue: "PENDING"),
                    AttemptCount = table.Column<int>(type: "integer", nullable: false, defaultValue: 0),
                    NextAttemptAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    WorkerId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: true),
                    LeaseToken = table.Column<Guid>(type: "uuid", nullable: true),
                    LeaseExpiresAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    ConfirmedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: true),
                    LastOutcome = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: true),
                    LastErrorCode = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_driver_outbox", x => x.MessageId);
                    table.CheckConstraint("CK_driver_outbox_confirmed", "(\"DeliveryState\" = 'SENT') = (\"ConfirmedAt\" IS NOT NULL)");
                    table.CheckConstraint("CK_driver_outbox_identity", "\"AggregateVersion\" >= 1 AND \"SchemaVersion\" = 1 AND \"MessageType\" IN ('DriverAvailable','DriverOffline','DriverReserved','DriverReservationReleased')");
                    table.CheckConstraint("CK_driver_outbox_lease", "(\"DeliveryState\" = 'LEASED' AND \"WorkerId\" IS NOT NULL AND \"LeaseToken\" IS NOT NULL AND \"LeaseExpiresAt\" IS NOT NULL) OR (\"DeliveryState\" <> 'LEASED' AND \"WorkerId\" IS NULL AND \"LeaseToken\" IS NULL AND \"LeaseExpiresAt\" IS NULL)");
                    table.CheckConstraint("CK_driver_outbox_reservation", "(\"MessageType\" IN ('DriverReserved','DriverReservationReleased')) = (\"ReservationId\" IS NOT NULL AND \"TripId\" IS NOT NULL)");
                    table.CheckConstraint("CK_driver_outbox_retry", "\"DeliveryState\" <> 'RETRY_WAIT' OR \"NextAttemptAt\" IS NOT NULL");
                    table.CheckConstraint("CK_driver_outbox_round", "\"MatchingRound\" IS NULL OR \"MatchingRound\" >= 0");
                    table.CheckConstraint("CK_driver_outbox_state", "\"DeliveryState\" IN ('PENDING','RETRY_WAIT','LEASED','SENT','PARKED') AND \"AttemptCount\" >= 0");
                });

            migrationBuilder.CreateIndex(
                name: "IX_driver_outbox_DeliveryState_NextAttemptAt_LeaseExpiresAt",
                table: "driver_outbox",
                columns: new[] { "DeliveryState", "NextAttemptAt", "LeaseExpiresAt" });

            migrationBuilder.CreateIndex(
                name: "IX_driver_outbox_DriverId_AggregateVersion_MessageType",
                table: "driver_outbox",
                columns: new[] { "DriverId", "AggregateVersion", "MessageType" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_driver_outbox_ReservationId_MessageType",
                table: "driver_outbox",
                columns: new[] { "ReservationId", "MessageType" },
                unique: true,
                filter: "\"ReservationId\" IS NOT NULL");
            migrationBuilder.Sql("""
                CREATE FUNCTION driver_outbox_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF (to_jsonb(NEW) - ARRAY['DeliveryState','AttemptCount','NextAttemptAt','WorkerId','LeaseToken','LeaseExpiresAt','ConfirmedAt','LastOutcome','LastErrorCode']) IS DISTINCT FROM
                       (to_jsonb(OLD) - ARRAY['DeliveryState','AttemptCount','NextAttemptAt','WorkerId','LeaseToken','LeaseExpiresAt','ConfirmedAt','LastOutcome','LastErrorCode']) THEN
                        RAISE EXCEPTION 'Outbox business intent is immutable';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER driver_outbox_immutable BEFORE UPDATE ON driver_outbox
                FOR EACH ROW EXECUTE FUNCTION driver_outbox_immutable();
                """);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            // Writers lock drivers before history/outgoing intents. Drain them in
            // that order, then retain these locks through guard, DDL and commit.
            // Keep the guard in a separate command for a post-lock RC snapshot.
            migrationBuilder.Sql("LOCK TABLE drivers IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_reservation_history IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("LOCK TABLE driver_outbox IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("""
                DO $$ BEGIN IF EXISTS (SELECT 1 FROM driver_outbox) OR EXISTS (SELECT 1 FROM driver_reservation_history WHERE matching_round IS NOT NULL OR correlation_id IS NOT NULL OR causation_id IS NOT NULL) THEN
                    RAISE EXCEPTION 'Outbox data requires explicit fenced rollback';
                END IF; END $$;
                DROP TRIGGER driver_outbox_immutable ON driver_outbox;
                DROP FUNCTION driver_outbox_immutable();
                """);
            migrationBuilder.DropTable(
                name: "driver_outbox");

            migrationBuilder.DropColumn(
                name: "causation_id",
                table: "driver_reservation_history");

            migrationBuilder.DropColumn(
                name: "correlation_id",
                table: "driver_reservation_history");

            migrationBuilder.DropColumn(
                name: "matching_round",
                table: "driver_reservation_history");
        }
    }
}
