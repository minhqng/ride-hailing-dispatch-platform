using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddTripAuthorityFoundation : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<double>(
                name: "dropoff_latitude",
                table: "trips",
                type: "double precision",
                nullable: true);

            migrationBuilder.AddColumn<double>(
                name: "dropoff_longitude",
                table: "trips",
                type: "double precision",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "fare_amount_minor",
                table: "trips",
                type: "bigint",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "fare_currency",
                table: "trips",
                type: "character varying(8)",
                maxLength: 8,
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "fare_frozen_at",
                table: "trips",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "fare_price_version",
                table: "trips",
                type: "character varying(32)",
                maxLength: 32,
                nullable: true);

            migrationBuilder.AddColumn<double>(
                name: "pickup_latitude",
                table: "trips",
                type: "double precision",
                nullable: true);

            migrationBuilder.AddColumn<double>(
                name: "pickup_longitude",
                table: "trips",
                type: "double precision",
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "dropoff_latitude",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "dropoff_longitude",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "fare_amount_minor",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "fare_currency",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "fare_frozen_at",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "fare_price_version",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "pickup_latitude",
                table: "trips");

            migrationBuilder.DropColumn(
                name: "pickup_longitude",
                table: "trips");
        }
    }
}
