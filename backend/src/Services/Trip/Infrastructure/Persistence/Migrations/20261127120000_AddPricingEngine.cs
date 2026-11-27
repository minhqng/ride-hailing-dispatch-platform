using System;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Trip.Infrastructure.Persistence;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    // P1/P2 production pricing: additive fare breakdown on trips and the
    // complete frozen quote-lock snapshot + route hash on trip_quotes.
    // All trip columns are nullable so legacy p0-v1 rows remain readable.
    [DbContext(typeof(TripDbContext))]
    [Migration("20261127120000_AddPricingEngine")]
    public partial class AddPricingEngine : Migration
    {
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            AddTripColumns(migrationBuilder);
            AddQuoteColumns(migrationBuilder);
        }

        protected override void Down(MigrationBuilder migrationBuilder)
        {
            DropQuoteColumns(migrationBuilder);
            DropTripColumns(migrationBuilder);
        }

        private static void AddTripColumns(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<double>(
                name: "fare_distance_meters", table: "trips",
                type: "double precision", nullable: true);
            migrationBuilder.AddColumn<double>(
                name: "fare_duration_seconds", table: "trips",
                type: "double precision", nullable: true);
            migrationBuilder.AddColumn<string>(
                name: "fare_distance_source", table: "trips",
                type: "character varying(16)", maxLength: 16, nullable: true);
            migrationBuilder.AddColumn<string>(
                name: "fare_route_hash", table: "trips",
                type: "character varying(64)", maxLength: 64, nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_base_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_distance_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_time_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_booking_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_toll_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_parking_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_waiting_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_subtotal_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_min_adjustment_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_surge_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<int>(
                name: "fare_surge_bps", table: "trips", type: "integer", nullable: true);
            migrationBuilder.AddColumn<string>(
                name: "promo_code", table: "trips",
                type: "character varying(32)", maxLength: 32, nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_promo_discount_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_tax_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<string>(
                name: "fare_tax_mode", table: "trips",
                type: "character varying(16)", maxLength: 16, nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_commission_minor", table: "trips", type: "bigint", nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "fare_driver_net_minor", table: "trips", type: "bigint", nullable: true);
        }

        private static void AddQuoteColumns(MigrationBuilder migrationBuilder)
        {
            // Existing advisory quotes predate the lock; defaults make them
            // explicitly legacy rather than silently redeemable.
            migrationBuilder.AddColumn<double>(
                name: "DistanceMeters", table: "trip_quotes",
                type: "double precision", nullable: false, defaultValue: 0.0);
            migrationBuilder.AddColumn<double>(
                name: "DurationSeconds", table: "trip_quotes",
                type: "double precision", nullable: false, defaultValue: 0.0);
            migrationBuilder.AddColumn<string>(
                name: "DistanceSource", table: "trip_quotes",
                type: "character varying(16)", maxLength: 16, nullable: false,
                defaultValue: "LEGACY");
            migrationBuilder.AddColumn<string>(
                name: "RouteHash", table: "trip_quotes",
                type: "character varying(64)", maxLength: 64, nullable: false,
                defaultValue: "");
            migrationBuilder.AddColumn<long>(
                name: "BaseMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "DistanceMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "TimeMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "BookingMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "TollMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "ParkingMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "WaitingMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "SubtotalMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "MinFareAdjustmentMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "SurgeMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<int>(
                name: "SurgeBps", table: "trip_quotes", type: "integer", nullable: false, defaultValue: 0);
            migrationBuilder.AddColumn<string>(
                name: "PromoCode", table: "trip_quotes",
                type: "character varying(32)", maxLength: 32, nullable: true);
            migrationBuilder.AddColumn<long>(
                name: "PromoDiscountMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "TaxMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<string>(
                name: "TaxMode", table: "trip_quotes",
                type: "character varying(16)", maxLength: 16, nullable: false,
                defaultValue: "INCLUDED");
            migrationBuilder.AddColumn<long>(
                name: "CommissionMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
            migrationBuilder.AddColumn<long>(
                name: "DriverNetMinor", table: "trip_quotes", type: "bigint", nullable: false, defaultValue: 0L);
        }

        private static void DropQuoteColumns(MigrationBuilder migrationBuilder)
        {
            foreach (var name in new[]
            {
                "DriverNetMinor", "CommissionMinor", "TaxMode", "TaxMinor",
                "PromoDiscountMinor", "PromoCode", "SurgeBps", "SurgeMinor",
                "MinFareAdjustmentMinor", "SubtotalMinor", "WaitingMinor",
                "ParkingMinor", "TollMinor", "BookingMinor", "TimeMinor",
                "DistanceMinor", "BaseMinor", "RouteHash", "DistanceSource",
                "DurationSeconds", "DistanceMeters",
            })
            {
                migrationBuilder.DropColumn(name: name, table: "trip_quotes");
            }
        }

        private static void DropTripColumns(MigrationBuilder migrationBuilder)
        {
            foreach (var name in new[]
            {
                "fare_driver_net_minor", "fare_commission_minor", "fare_tax_mode",
                "fare_tax_minor", "fare_promo_discount_minor", "promo_code",
                "fare_surge_bps", "fare_surge_minor", "fare_min_adjustment_minor",
                "fare_subtotal_minor", "fare_waiting_minor", "fare_parking_minor",
                "fare_toll_minor", "fare_booking_minor", "fare_time_minor",
                "fare_distance_minor", "fare_base_minor", "fare_route_hash",
                "fare_distance_source", "fare_duration_seconds", "fare_distance_meters",
            })
            {
                migrationBuilder.DropColumn(name: name, table: "trips");
            }
        }
    }
}
