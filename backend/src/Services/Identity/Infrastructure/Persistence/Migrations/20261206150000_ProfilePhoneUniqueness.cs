using Identity.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Identity.Infrastructure.Persistence.Migrations
{
    // P1-2: the contact phone becomes an editable profile value, so uniqueness
    // has to be enforced by the database rather than only by a pre-check that
    // concurrent updates can both pass. Existing data is already unique: the
    // phone was seeded from the (unique) account identifier at registration and
    // is null for every email-identified account.
    [DbContext(typeof(IdentityDbContext))]
    [Migration("20261206150000_ProfilePhoneUniqueness")]
    public partial class ProfilePhoneUniqueness : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateIndex(
                name: "ux_identity_accounts_phone",
                table: "identity_accounts",
                column: "phone",
                unique: true,
                filter: "\"phone\" IS NOT NULL");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(name: "ux_identity_accounts_phone", table: "identity_accounts");
        }
    }
}
