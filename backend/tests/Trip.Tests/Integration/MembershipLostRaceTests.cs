using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// R1-O3 adjudication harness: the lost race on the rider_memberships primary
// key, executed against real PostgreSQL 18.6.
//
// The race is forced deterministically instead of by timing: an interceptor
// plants the competing row through a SEPARATE committed connection at the exact
// moment EF is about to INSERT the rider's membership row. The context's ambient
// transaction therefore receives a genuine 23505, and the assertions record the
// ACTUAL SQLSTATE PostgreSQL reported plus whatever the catch handler was able to
// do next.
//
// A negative control proves the harness can see a truly aborted transaction
// (25P02) on this PostgreSQL version, so a passing recovery assertion is a
// measurement and not an artefact.
[Collection(TripDatabaseCollection.Name)]
public sealed class MembershipLostRaceTests(TripPostgresFixture postgres)
{
    private static string Rider() => "rider-lostrace-" + Guid.NewGuid().ToString("N");

    private static async Task<string> FreshSchemaAsync(string connectionString, string prefix)
    {
        var schema = prefix + Guid.NewGuid().ToString("N");
        await using var connection = new NpgsqlConnection(connectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand("CREATE SCHEMA " + schema, connection);
        await command.ExecuteNonQueryAsync();
        var scoped = new NpgsqlConnectionStringBuilder(connectionString) { SearchPath = schema }
            .ConnectionString;
        await using var db = new TripDbContext(
            new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(scoped).Options);
        await db.Database.MigrateAsync();
        return scoped;
    }

    private static DbContextOptions<TripDbContext> Scoped(string connection) =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connection).Options;

    private static async Task SeedRivalAsync(string connection, string rider, string tier)
    {
        await using var seed = new NpgsqlConnection(connection);
        await seed.OpenAsync();
        await using var insert = new NpgsqlCommand(
            "INSERT INTO rider_memberships " +
            "(\"RiderId\", \"Tier\", \"IsOverride\", \"OverrideReason\", \"CreatedAt\", \"UpdatedAt\") " +
            "VALUES (@rider, @tier, false, NULL, now(), now())", seed);
        insert.Parameters.AddWithValue("rider", rider);
        insert.Parameters.AddWithValue("tier", tier);
        await insert.ExecuteNonQueryAsync();
    }

    [Fact]
    public async Task Lost_race_on_membership_insert_leaves_the_ambient_transaction_usable()
    {
        var connection = await FreshSchemaAsync(postgres.ConnectionString, "lostrace_");
        var rider = Rider();
        var preMark = "pre-mark-" + rider;
        var rivalUpdatedAt = DateTime.UtcNow.AddMinutes(-7);
        var interceptor = new PlantRivalMembershipInterceptor();
        interceptor.Arm(connection, rider, "SILVER", rivalUpdatedAt);
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(connection)
            .AddInterceptors(interceptor)
            .Options;

        await using var db = new TripDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync();

        // Work already written before the membership recompute. This stands in for
        // the cash_collections insert the endpoint performs at .119.
        await db.Database.ExecuteSqlAsync($"""
            INSERT INTO rider_memberships
                ("RiderId", "Tier", "IsOverride", "OverrideReason", "CreatedAt", "UpdatedAt")
            VALUES ({preMark}, 'GOLD', false, NULL, {DateTime.UtcNow}, {DateTime.UtcNow})
            """);

        var service = new MembershipService(db, new MembershipOptions());
        Exception? propagated = null;
        MembershipSnapshot? snapshot = null;
        try
        {
            snapshot = await service.GetAsync(rider, DateTime.UtcNow);
        }
        catch (Exception ex)
        {
            propagated = ex;
        }

        // The ambient transaction must still accept statements after the caught
        // unique violation. On PostgreSQL 18.6 an unrecovered 23505 would abort it.
        Exception? probeFailure = null;
        var probeCount = -1;
        try
        {
            probeCount = await db.Memberships.AsNoTracking().CountAsync(x => x.RiderId == rider);
        }
        catch (Exception ex)
        {
            probeFailure = ex;
        }

        await tx.CommitAsync();

        // Re-observe from a brand-new connection: what actually committed?
        await using var verify = new TripDbContext(Scoped(connection));
        var committedRival = await verify.Memberships.AsNoTracking()
            .SingleOrDefaultAsync(x => x.RiderId == rider);
        var committedPreMark = await verify.Memberships.AsNoTracking()
            .AnyAsync(x => x.RiderId == preMark);

        // 1. The unique violation really happened, and it was 23505.
        Assert.Equal(1, interceptor.PlantCount);
        Assert.Equal("23505", interceptor.ObservedSqlState);
        Assert.IsAssignableFrom<DbUpdateException>(interceptor.ObservedFailure);

        // 2. Nothing escaped the handler: the predicted 25P02 did not occur.
        Assert.Null(propagated);

        // 3. The follow-up query in the catch block ran on a usable transaction.
        Assert.Null(probeFailure);
        Assert.Equal(1, probeCount);

        // 4. The handler returned the committed winner, not a fabricated timestamp.
        Assert.NotNull(snapshot);
        Assert.Equal(rivalUpdatedAt, snapshot!.UpdatedAt, TimeSpan.FromMilliseconds(1));

        // 5. The pre-recompute write was NOT lost: recovery did not roll back the unit.
        Assert.True(committedPreMark);
        Assert.NotNull(committedRival);
        Assert.Equal(1, await verify.Memberships.AsNoTracking().CountAsync(x => x.RiderId == rider));
    }

    // Negative control: the same SQLSTATE sequence WITHOUT the EF savepoint. A raw
    // duplicate insert inside an explicit transaction aborts it, and the very next
    // statement fails with 25P02. This proves the harness detects an unrecovered
    // aborted transaction on this exact server, so the assertion above is a
    // measurement.
    [Fact]
    public async Task Control_unrecovered_unique_violation_aborts_the_transaction_with_25P02()
    {
        var connection = await FreshSchemaAsync(postgres.ConnectionString, "control_");
        var rider = Rider();
        await SeedRivalAsync(connection, rider, "SILVER");

        await using var db = new TripDbContext(Scoped(connection));
        await using var tx = await db.Database.BeginTransactionAsync();

        // Raw SQL bypasses the EF modification-batch savepoint boundary.
        Exception? conflict = null;
        try
        {
            await db.Database.ExecuteSqlAsync($"""
                INSERT INTO rider_memberships
                    ("RiderId", "Tier", "IsOverride", "OverrideReason", "CreatedAt", "UpdatedAt")
                VALUES ({rider}, 'SILVER', false, NULL, {DateTime.UtcNow}, {DateTime.UtcNow})
                """);
        }
        catch (Exception ex)
        {
            conflict = ex;
        }

        Exception? probeFailure = null;
        try
        {
            await db.Memberships.AsNoTracking().CountAsync(x => x.RiderId == rider);
        }
        catch (Exception ex)
        {
            probeFailure = ex;
        }

        Assert.NotNull(conflict);
        Assert.Equal("23505", PlantRivalMembershipInterceptor.Describe(conflict).SqlState);
        Assert.NotNull(probeFailure);
        Assert.Equal("25P02", PlantRivalMembershipInterceptor.Describe(probeFailure).SqlState);
    }

    // EF Core creates the recovery boundary itself when an explicit transaction is
    // already open. Capture the precondition its modification-batch executor checks
    // (SupportsSavepoints) plus a real CreateSavepoint/RollbackToSavepoint cycle on
    // the installed provider, so the mechanism is observed and not assumed.
    [Fact]
    public async Task Installed_provider_reports_savepoint_support_and_the_contract_works()
    {
        var connection = await FreshSchemaAsync(postgres.ConnectionString, "savepoint_");
        var rider = Rider();
        var keepMark = "keep-mark-" + rider;
        await SeedRivalAsync(connection, rider, "SILVER");

        await using var db = new TripDbContext(Scoped(connection));
        await using var tx = await db.Database.BeginTransactionAsync();

        Assert.True(tx.SupportsSavepoints);

        await db.Database.ExecuteSqlAsync($"""
            INSERT INTO rider_memberships
                ("RiderId", "Tier", "IsOverride", "OverrideReason", "CreatedAt", "UpdatedAt")
            VALUES ({keepMark}, 'BRONZE', false, NULL, {DateTime.UtcNow}, {DateTime.UtcNow})
            """);

        await tx.CreateSavepointAsync("r1_o3_probe");
        Exception? conflict = null;
        try
        {
            await db.Database.ExecuteSqlAsync($"""
                INSERT INTO rider_memberships
                    ("RiderId", "Tier", "IsOverride", "OverrideReason", "CreatedAt", "UpdatedAt")
                VALUES ({rider}, 'SILVER', false, NULL, {DateTime.UtcNow}, {DateTime.UtcNow})
                """);
        }
        catch (Exception ex)
        {
            conflict = ex;
        }

        Assert.Equal("23505", PlantRivalMembershipInterceptor.Describe(conflict).SqlState);
        await tx.RollbackToSavepointAsync("r1_o3_probe");

        // Usable after ROLLBACK TO SAVEPOINT, and the pre-savepoint row survives.
        Assert.Equal("BRONZE", await db.Memberships.AsNoTracking()
            .Where(x => x.RiderId == keepMark).Select(x => x.Tier).SingleAsync());
        await tx.CommitAsync();

        await using var verify = new TripDbContext(Scoped(connection));
        Assert.True(await verify.Memberships.AsNoTracking().AnyAsync(x => x.RiderId == keepMark));
    }
}
