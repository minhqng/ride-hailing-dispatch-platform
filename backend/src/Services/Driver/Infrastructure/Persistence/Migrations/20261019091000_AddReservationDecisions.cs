using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Driver.Infrastructure.Persistence.Migrations;

[DbContext(typeof(DriverDbContext))]
[Migration("20261019091000_AddReservationDecisions")]
public sealed class AddReservationDecisions : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        CREATE TABLE driver_reservation_decisions (
            reservation_id uuid PRIMARY KEY,
            driver_id text NOT NULL CHECK (length(btrim(driver_id)) > 0),
            trip_id uuid NOT NULL,
            expected_version integer NOT NULL CHECK (expected_version >= 0),
            reason text NOT NULL CHECK (length(reason) > 0),
            decided_at timestamp with time zone NOT NULL
        );
        CREATE FUNCTION reject_reservation_decision_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            RAISE EXCEPTION 'Reservation decisions are immutable' USING ERRCODE = '23514';
        END;
        $$;
        CREATE TRIGGER immutable_reservation_decisions BEFORE UPDATE OR DELETE ON driver_reservation_decisions
            FOR EACH ROW EXECUTE FUNCTION reject_reservation_decision_mutation();
        """);

    protected override void Down(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        DO $$ BEGIN
            IF EXISTS (SELECT 1 FROM driver_reservation_decisions) THEN
                RAISE EXCEPTION 'Cannot remove permanent reservation rejection fences';
            END IF;
        END $$;
        DROP TABLE driver_reservation_decisions;
        DROP FUNCTION reject_reservation_decision_mutation();
        """);
}
