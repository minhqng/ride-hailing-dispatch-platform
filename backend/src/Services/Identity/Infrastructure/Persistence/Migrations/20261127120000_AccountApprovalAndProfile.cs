using System;
using Identity.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Identity.Infrastructure.Persistence.Migrations
{
    // Adds the registration approval gate and optional profile fields.
    // Existing accounts (including admin-created ones) are approved by
    // default so this migration never silently locks out an operator-created
    // account. New Driver registrations explicitly start unapproved.
    [DbContext(typeof(IdentityDbContext))]
    [Migration("20261127120000_AccountApprovalAndProfile")]
    public partial class AccountApprovalAndProfile : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<bool>(
                name: "approved",
                table: "identity_accounts",
                type: "boolean",
                nullable: false,
                defaultValue: true);

            migrationBuilder.AddColumn<string>(
                name: "display_name",
                table: "identity_accounts",
                type: "character varying(100)",
                maxLength: 100,
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "phone",
                table: "identity_accounts",
                type: "character varying(32)",
                maxLength: 32,
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(name: "approved", table: "identity_accounts");
            migrationBuilder.DropColumn(name: "display_name", table: "identity_accounts");
            migrationBuilder.DropColumn(name: "phone", table: "identity_accounts");
        }
    }
}
