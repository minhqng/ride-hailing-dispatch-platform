using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddDriverSourceFence : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "SourceAggregateId",
                table: "trip_message_receipts",
                type: "character varying(256)",
                maxLength: 256,
                nullable: false,
                defaultValue: "");

            migrationBuilder.AddColumn<long>(
                name: "SourceVersion",
                table: "trip_message_receipts",
                type: "bigint",
                nullable: true);

            migrationBuilder.CreateIndex(
                name: "IX_trip_message_receipts_TripId_SourceAggregateId_SourceVersion",
                table: "trip_message_receipts",
                columns: new[] { "TripId", "SourceAggregateId", "SourceVersion" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "IX_trip_message_receipts_TripId_SourceAggregateId_SourceVersion",
                table: "trip_message_receipts");

            migrationBuilder.DropColumn(
                name: "SourceAggregateId",
                table: "trip_message_receipts");

            migrationBuilder.DropColumn(
                name: "SourceVersion",
                table: "trip_message_receipts");
        }
    }
}
