using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Driver.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverProfile : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "display_name",
                table: "drivers",
                type: "character varying(100)",
                maxLength: 100,
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "vehicle_color",
                table: "drivers",
                type: "character varying(40)",
                maxLength: 40,
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "vehicle_model",
                table: "drivers",
                type: "character varying(80)",
                maxLength: 80,
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "vehicle_plate",
                table: "drivers",
                type: "character varying(24)",
                maxLength: 24,
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "display_name",
                table: "drivers");

            migrationBuilder.DropColumn(
                name: "vehicle_color",
                table: "drivers");

            migrationBuilder.DropColumn(
                name: "vehicle_model",
                table: "drivers");

            migrationBuilder.DropColumn(
                name: "vehicle_plate",
                table: "drivers");
        }
    }
}
