using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverRuntimeOperations : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "driver_runtime_operations",
                columns: table => new
                {
                    OperationId = table.Column<Guid>(type: "uuid", nullable: false),
                    CommandJson = table.Column<string>(type: "text", nullable: false),
                    Kind = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    DriverId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    ReservationId = table.Column<Guid>(type: "uuid", nullable: false),
                    Version = table.Column<int>(type: "integer", nullable: false),
                    CommittedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_driver_runtime_operations", x => new { x.Kind, x.OperationId });
                });

            migrationBuilder.CreateIndex(
                name: "IX_driver_runtime_operations_ReservationId",
                table: "driver_runtime_operations",
                column: "ReservationId",
                unique: true,
                filter: "\"Kind\" = 'Accept'");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.Sql("LOCK TABLE driver_runtime_operations IN ACCESS EXCLUSIVE MODE");
            migrationBuilder.Sql("DO $$ BEGIN IF EXISTS (SELECT 1 FROM driver_runtime_operations) THEN RAISE EXCEPTION 'Retain committed acceptance and release receipts'; END IF; END $$;");
            migrationBuilder.DropTable(
                name: "driver_runtime_operations");
        }
    }
}
