using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations;

/// <summary>
/// Durable, Driver-owned lifecycle replay/order fence. Existing rows remain
/// NULL until their next authenticated GoOnline; migration deliberately does
/// not invent a session, message or location timestamp for legacy rows.
/// </summary>
[DbContext(typeof(DriverDbContext))]
[Migration("20261018103000_AddDriverLifecycleCommandFence")]
public partial class AddDriverLifecycleCommandFence : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<string>(
            name: "lifecycle_session_id",
            table: "drivers",
            type: "text",
            nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "lifecycle_sequence_no",
            table: "drivers",
            type: "bigint",
            nullable: true);
        migrationBuilder.AddColumn<string>(
            name: "lifecycle_message_id",
            table: "drivers",
            type: "text",
            nullable: true);
        migrationBuilder.AddColumn<DateTime>(
            name: "lifecycle_captured_at",
            table: "drivers",
            type: "timestamp with time zone",
            nullable: true);
        migrationBuilder.AddColumn<string>(
            name: "lifecycle_command",
            table: "drivers",
            type: "character varying(16)",
            maxLength: 16,
            nullable: true);
        migrationBuilder.AddCheckConstraint(
            name: "CK_drivers_lifecycle_fence_shape",
            table: "drivers",
            sql: "(lifecycle_session_id IS NULL AND lifecycle_sequence_no IS NULL AND lifecycle_message_id IS NULL AND lifecycle_captured_at IS NULL AND lifecycle_command IS NULL) OR (lifecycle_session_id IS NOT NULL AND lifecycle_sequence_no >= 0 AND lifecycle_message_id IS NOT NULL AND lifecycle_captured_at IS NOT NULL AND lifecycle_command IN ('GO_ONLINE', 'GO_OFFLINE'))");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropCheckConstraint(name: "CK_drivers_lifecycle_fence_shape", table: "drivers");
        migrationBuilder.DropColumn(name: "lifecycle_session_id", table: "drivers");
        migrationBuilder.DropColumn(name: "lifecycle_sequence_no", table: "drivers");
        migrationBuilder.DropColumn(name: "lifecycle_message_id", table: "drivers");
        migrationBuilder.DropColumn(name: "lifecycle_captured_at", table: "drivers");
        migrationBuilder.DropColumn(name: "lifecycle_command", table: "drivers");
    }
}
