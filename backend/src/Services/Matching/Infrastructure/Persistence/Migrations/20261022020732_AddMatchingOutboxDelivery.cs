using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Matching.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddMatchingOutboxDelivery : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<int>(
                name: "AttemptCount",
                table: "matching_outbox",
                type: "integer",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.AddColumn<DateTime>(
                name: "ConfirmedAt",
                table: "matching_outbox",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "DeliveryState",
                table: "matching_outbox",
                type: "character varying(16)",
                maxLength: 16,
                nullable: false,
                defaultValue: "PENDING");

            migrationBuilder.AddColumn<string>(
                name: "LastErrorCode",
                table: "matching_outbox",
                type: "character varying(128)",
                maxLength: 128,
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "LastOutcome",
                table: "matching_outbox",
                type: "character varying(32)",
                maxLength: 32,
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "LeaseExpiresAt",
                table: "matching_outbox",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<Guid>(
                name: "LeaseToken",
                table: "matching_outbox",
                type: "uuid",
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "NextAttemptAt",
                table: "matching_outbox",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "WorkerId",
                table: "matching_outbox",
                type: "character varying(128)",
                maxLength: 128,
                nullable: true);

            migrationBuilder.CreateIndex(
                name: "IX_matching_outbox_DeliveryState_NextAttemptAt_LeaseExpiresAt",
                table: "matching_outbox",
                columns: new[] { "DeliveryState", "NextAttemptAt", "LeaseExpiresAt" });

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_outbox_confirmed",
                table: "matching_outbox",
                sql: "(\"DeliveryState\" = 'SENT') = (\"ConfirmedAt\" IS NOT NULL)");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_outbox_lease",
                table: "matching_outbox",
                sql: "(\"DeliveryState\" = 'LEASED' AND \"WorkerId\" IS NOT NULL AND \"LeaseToken\" IS NOT NULL AND \"LeaseExpiresAt\" IS NOT NULL) OR (\"DeliveryState\" <> 'LEASED' AND \"WorkerId\" IS NULL AND \"LeaseToken\" IS NULL AND \"LeaseExpiresAt\" IS NULL)");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_outbox_retry",
                table: "matching_outbox",
                sql: "\"DeliveryState\" <> 'RETRY_WAIT' OR \"NextAttemptAt\" IS NOT NULL");

            migrationBuilder.AddCheckConstraint(
                name: "CK_matching_outbox_state",
                table: "matching_outbox",
                sql: "\"DeliveryState\" IN ('PENDING','RETRY_WAIT','LEASED','SENT','PARKED') AND \"AttemptCount\" >= 0");
            migrationBuilder.Sql("""
                CREATE FUNCTION matching_outbox_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF (to_jsonb(NEW) - ARRAY['DeliveryState','AttemptCount','NextAttemptAt','WorkerId','LeaseToken','LeaseExpiresAt','ConfirmedAt','LastOutcome','LastErrorCode']) IS DISTINCT FROM
                       (to_jsonb(OLD) - ARRAY['DeliveryState','AttemptCount','NextAttemptAt','WorkerId','LeaseToken','LeaseExpiresAt','ConfirmedAt','LastOutcome','LastErrorCode']) THEN
                        RAISE EXCEPTION 'Outbox business intent is immutable';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER matching_outbox_immutable BEFORE UPDATE ON matching_outbox
                FOR EACH ROW EXECUTE FUNCTION matching_outbox_immutable();
                """);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            // Drain claim/settlement writers before the guard's fresh RC snapshot;
            // the migration transaction retains exclusion through all column DDL.
            migrationBuilder.Sql("LOCK TABLE matching_outbox IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("""
                DO $$ BEGIN IF EXISTS (SELECT 1 FROM matching_outbox WHERE "DeliveryState" <> 'PENDING' OR "AttemptCount" <> 0 OR "NextAttemptAt" IS NOT NULL OR "WorkerId" IS NOT NULL OR "LeaseToken" IS NOT NULL OR "LeaseExpiresAt" IS NOT NULL OR "ConfirmedAt" IS NOT NULL OR "LastOutcome" IS NOT NULL OR "LastErrorCode" IS NOT NULL) THEN
                    RAISE EXCEPTION 'Outbox data requires explicit fenced rollback';
                END IF; END $$;
                DROP TRIGGER matching_outbox_immutable ON matching_outbox;
                DROP FUNCTION matching_outbox_immutable();
                """);
            migrationBuilder.DropIndex(
                name: "IX_matching_outbox_DeliveryState_NextAttemptAt_LeaseExpiresAt",
                table: "matching_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_outbox_confirmed",
                table: "matching_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_outbox_lease",
                table: "matching_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_outbox_retry",
                table: "matching_outbox");

            migrationBuilder.DropCheckConstraint(
                name: "CK_matching_outbox_state",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "AttemptCount",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "ConfirmedAt",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "DeliveryState",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "LastErrorCode",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "LastOutcome",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "LeaseExpiresAt",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "LeaseToken",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "NextAttemptAt",
                table: "matching_outbox");

            migrationBuilder.DropColumn(
                name: "WorkerId",
                table: "matching_outbox");
        }
    }
}
