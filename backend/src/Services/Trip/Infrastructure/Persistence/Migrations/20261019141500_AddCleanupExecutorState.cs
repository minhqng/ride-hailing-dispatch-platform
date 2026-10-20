using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Trip.Infrastructure.Persistence.Migrations
{
    /// <inheritdoc />
    // durable execution state for the cancellation cleanup
    // executor. Strictly additive columns with defaults — existing obligation
    // rows (backfilled by AddCancellationCleanup) become claimable Pending
    // work without changing any identity or inserted lineage. The executor
    // runs standalone raw SQL claims; these columns are not touched by other
    // trip transactions.
    public partial class AddCleanupExecutorState : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<int>(
                name: "ExecutorState",
                table: "trip_cleanup_intents",
                type: "integer",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.AddColumn<int>(
                name: "AttemptCount",
                table: "trip_cleanup_intents",
                type: "integer",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.AddColumn<string>(
                name: "ClaimedBy",
                table: "trip_cleanup_intents",
                type: "character varying(128)",
                maxLength: 128,
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "ClaimExpiresUtc",
                table: "trip_cleanup_intents",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "LastAttemptUtc",
                table: "trip_cleanup_intents",
                type: "timestamp with time zone",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "LastError",
                table: "trip_cleanup_intents",
                type: "character varying(512)",
                maxLength: 512,
                nullable: true);

            migrationBuilder.AddColumn<DateTime>(
                name: "CompletedUtc",
                table: "trip_cleanup_intents",
                type: "timestamp with time zone",
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "CompletedUtc",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "LastError",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "LastAttemptUtc",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "ClaimExpiresUtc",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "ClaimedBy",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "AttemptCount",
                table: "trip_cleanup_intents");

            migrationBuilder.DropColumn(
                name: "ExecutorState",
                table: "trip_cleanup_intents");
        }
    }
}
