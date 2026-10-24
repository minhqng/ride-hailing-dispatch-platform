using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Matching.Infrastructure.Persistence.Migrations;

[DbContext(typeof(MatchingDbContext))]
[Migration("20261024000100_AddRescueAdmission")]
public sealed partial class AddRescueAdmission : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder) =>
        migrationBuilder.AddColumn<string>("RescueAdmissionJson", "matching_inputs", type: "jsonb", nullable: true);

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        // Match runtime writes: round/input before outbox. Drain all writers
        // before evaluating evidence or removing any newer schema.
        migrationBuilder.Sql("LOCK TABLE matching_rounds, matching_inputs IN ACCESS EXCLUSIVE MODE");
        migrationBuilder.Sql("LOCK TABLE matching_outbox IN ACCESS EXCLUSIVE MODE");
        migrationBuilder.Sql("""
            DO $$ BEGIN IF EXISTS (SELECT 1 FROM matching_outbox WHERE "DeliveryState" <> 'PENDING' OR "AttemptCount" <> 0 OR "NextAttemptAt" IS NOT NULL OR "WorkerId" IS NOT NULL OR "LeaseToken" IS NOT NULL OR "LeaseExpiresAt" IS NOT NULL OR "ConfirmedAt" IS NOT NULL OR "LastOutcome" IS NOT NULL OR "LastErrorCode" IS NOT NULL) THEN
                RAISE EXCEPTION 'Outbox data requires explicit fenced rollback';
            END IF; END $$;
            """);
        migrationBuilder.Sql("""
            DO $$ BEGIN
                IF EXISTS (SELECT 1 FROM matching_inputs WHERE "RescueAdmissionJson" IS NOT NULL) THEN
                    RAISE EXCEPTION 'Cannot remove durable rescue admission lineage';
                END IF;
                IF EXISTS (SELECT 1 FROM matching_inputs i JOIN matching_rounds r
                    ON r.trip_id = i."TripId" AND r.matching_round = i."MatchingRound"
                    WHERE r.status = 'PROCESSING') THEN
                    RAISE EXCEPTION 'Progressive matching evidence exists; preserve live accepted input schema';
                END IF;
            END $$;
            """);
        migrationBuilder.DropColumn("RescueAdmissionJson", "matching_inputs");
    }
}
