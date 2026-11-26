using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddCommercialContract : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "payment_method",
                table: "trips",
                type: "character varying(16)",
                maxLength: 16,
                nullable: false,
                defaultValue: "CASH");

            migrationBuilder.AddColumn<string>(
                name: "service_tier",
                table: "trips",
                type: "character varying(16)",
                maxLength: 16,
                nullable: false,
                defaultValue: "MOTORBIKE");

            migrationBuilder.CreateTable(
                name: "trip_quotes",
                columns: table => new
                {
                    QuoteId = table.Column<Guid>(type: "uuid", nullable: false),
                    RiderId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    PickupLatitude = table.Column<double>(type: "double precision", nullable: false),
                    PickupLongitude = table.Column<double>(type: "double precision", nullable: false),
                    DropoffLatitude = table.Column<double>(type: "double precision", nullable: false),
                    DropoffLongitude = table.Column<double>(type: "double precision", nullable: false),
                    ServiceTier = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    PaymentMethod = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    FareAmountMinor = table.Column<long>(type: "bigint", nullable: false),
                    FareCurrency = table.Column<string>(type: "character varying(8)", maxLength: 8, nullable: false),
                    FarePriceVersion = table.Column<string>(type: "character varying(32)", maxLength: 32, nullable: false),
                    DistanceKm = table.Column<double>(type: "double precision", nullable: false),
                    EtaMinutes = table.Column<int>(type: "integer", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    ExpiresAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_trip_quotes", x => x.QuoteId);
                });

            migrationBuilder.CreateIndex(
                name: "IX_trip_quotes_RiderId_ExpiresAt",
                table: "trip_quotes",
                columns: new[] { "RiderId", "ExpiresAt" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "trip_quotes");

            migrationBuilder.DropColumn(
                name: "payment_method",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "service_tier",
                table: "trips");
        }
    }
}
