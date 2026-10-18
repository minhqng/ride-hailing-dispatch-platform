using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

/// <summary>
/// A PostgreSQL backend loss while COMMIT is executing is intentionally
/// non-conclusive. The deferred trigger supplies a database-visible commit
/// gate; no timer is used to guess where the application is in its command.
/// </summary>
[Collection(DriverPostgresCollection.Name)]
public sealed class CommitOutcomeAmbiguityTests
{
    private readonly DriverPostgresFixture _pg;

    public CommitOutcomeAmbiguityTests(DriverPostgresFixture pg) => _pg = pg;

    [Fact]
    public async Task BackendLostDuringCommit_ReturnsNonConclusiveOutcome()
    {
        var database = "drivercommit" + Guid.NewGuid().ToString("N")[..12];
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var create = new NpgsqlCommand($"CREATE DATABASE \"{database}\"", admin);
            await create.ExecuteNonQueryAsync();
        }

        var baseConnection = new NpgsqlConnectionStringBuilder(_pg.ConnectionString)
        {
            Database = database,
        }.ConnectionString;
        var options = _pg.PgOptions(baseConnection + ";Application Name=driver-commit-ambiguity");
        await using (var db = new DriverDbContext(options))
            await db.Database.MigrateAsync();
        await DriverSeed.SeedAvailableAsync(options, "commit-ambiguity", 0);

        await using (var setup = new NpgsqlConnection(baseConnection))
        {
            await setup.OpenAsync();
            await using var command = new NpgsqlCommand(
                "CREATE FUNCTION test_pause_commit() RETURNS trigger LANGUAGE plpgsql AS " +
                "$$ BEGIN PERFORM pg_sleep(10); RETURN NULL; END; $$; " +
                "CREATE CONSTRAINT TRIGGER test_pause_commit_trigger AFTER UPDATE ON drivers " +
                "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_pause_commit();", setup);
            await command.ExecuteNonQueryAsync();
        }

        var service = DriverBuilders.GoOfflineService(options);
        var operation = service.GoOfflineAsync(DriverBuilders.GoOffline("commit-ambiguity", 0));
        var pid = await WaitForCommitBackendAsync(baseConnection, TimeSpan.FromSeconds(30));

        await using (var killer = new NpgsqlConnection(baseConnection))
        {
            await killer.OpenAsync();
            await using var terminate = new NpgsqlCommand("SELECT pg_terminate_backend($1)", killer);
            terminate.Parameters.AddWithValue(pid);
            Assert.True((bool)(await terminate.ExecuteScalarAsync())!);
        }

        var outcome = await operation.WaitAsync(TimeSpan.FromSeconds(30));
        Assert.IsType<GoOfflineOutcome.CommitOutcomeUnknown>(outcome);
    }

    internal static async Task<int> WaitForCommitBackendAsync(string connectionString, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow + timeout;
        while (DateTime.UtcNow < deadline)
        {
            await using var probe = new NpgsqlConnection(connectionString);
            await probe.OpenAsync();
            await using var command = new NpgsqlCommand(
                "SELECT pid FROM pg_stat_activity " +
                "WHERE application_name = 'driver-commit-ambiguity' " +
                "AND state = 'active' AND query = 'COMMIT' LIMIT 1", probe);
            var result = await command.ExecuteScalarAsync();
            if (result is int pid)
                return pid;
            await Task.Delay(25);
        }

        throw new TimeoutException("Driver transaction did not reach the PostgreSQL COMMIT gate.");
    }
}
