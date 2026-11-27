using System;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Trip.Infrastructure.Persistence;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    [DbContext(typeof(TripDbContext))]
    [Migration("20261127130000_AddMembership")]
    public partial class AddMembership : Migration
    {
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "membership_tier", table: "trips",
                type: "character varying(16)", maxLength: 16, nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_membership_discount_minor", table: "trips",
                type: "bigint", nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "MembershipTier", table: "trip_quotes",
                type: "character varying(16)", maxLength: 16, nullable: false,
                defaultValue: "BRONZE");
            migrationBuilder.AddColumn<long>(
                name: "MembershipDiscountMinor", table: "trip_quotes",
                type: "bigint", nullable: false, defaultValue: 0L);

            migrationBuilder.CreateTable(
                name: "rider_memberships",
                columns: table => new
                {
                    RiderId = table.Column<string>(type: "character varying(128)", maxLength: 128, nullable: false),
                    Tier = table.Column<string>(type: "character varying(16)", maxLength: 16, nullable: false),
                    IsOverride = table.Column<bool>(type: "boolean", nullable: false),
                    OverrideReason = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: true),
                    CreatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                    UpdatedAt = table.Column<DateTime>(type: "timestamp with time zone", nullable: false),
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_rider_memberships", x => x.RiderId);
                });

            migrationBuilder.CreateIndex(
                name: "IX_rider_memberships_Tier",
                table: "rider_memberships",
                column: "Tier");
        }

        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(name: "rider_memberships");
            migrationBuilder.DropColumn(name: "MembershipDiscountMinor", table: "trip_quotes");
            migrationBuilder.DropColumn(name: "MembershipTier", table: "trip_quotes");
            migrationBuilder.DropColumn(name: "fare_membership_discount_minor", table: "trips");
            migrationBuilder.DropColumn(name: "membership_tier", table: "trips");
        }
    }
}
