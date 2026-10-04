using Npgsql;
using Testcontainers.PostgreSql;

namespace Messaging.Tests;

[Collection(IntegrationCollection.Name)]
public sealed class PostgresIsolationTests
{
    [Fact]
    public async Task Least_privilege_service_login_can_connect_only_to_its_database()
    {
        await using var postgres = new PostgreSqlBuilder("postgres:18.6")
            .WithDatabase("identity_db")
            .WithUsername("postgres")
            .WithPassword("test-superuser-only")
            .Build();
        await postgres.StartAsync();

        var adminBuilder = new NpgsqlConnectionStringBuilder(postgres.GetConnectionString());
        await using (var admin = new NpgsqlConnection(adminBuilder.ConnectionString))
        {
            await admin.OpenAsync();
            foreach (var sql in new[]
            {
                "CREATE ROLE identity_app LOGIN PASSWORD 'identity-test'",
                "CREATE DATABASE trip_db",
                "REVOKE CONNECT ON DATABASE trip_db FROM PUBLIC",
                "GRANT CONNECT ON DATABASE identity_db TO identity_app",
                "REVOKE CONNECT ON DATABASE identity_db FROM PUBLIC"
            })
            {
                await using var setup = new NpgsqlCommand(sql, admin);
                await setup.ExecuteNonQueryAsync();
            }
        }

        var ownDb = new NpgsqlConnectionStringBuilder(postgres.GetConnectionString())
        {
            Username = "identity_app",
            Password = "identity-test"
        };
        await using (var ownConnection = new NpgsqlConnection(ownDb.ConnectionString))
            await ownConnection.OpenAsync();

        var crossDb = new NpgsqlConnectionStringBuilder(ownDb.ConnectionString)
        {
            Database = "trip_db"
        };
        await using var crossConnection = new NpgsqlConnection(crossDb.ConnectionString);
        var exception = await Assert.ThrowsAsync<PostgresException>(() => crossConnection.OpenAsync());
        Assert.Contains("permission denied", exception.Message, StringComparison.OrdinalIgnoreCase);
    }
}
