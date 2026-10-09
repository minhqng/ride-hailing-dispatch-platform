using Dapper;
using Npgsql;
using Payment.Domain;
using Payment.Persistence;
using Testcontainers.PostgreSql;

namespace Payment.Tests;

public sealed class PaymentEventAtomicityTests
{
    [Fact]
    public async Task Event_insert_failure_rolls_back_operation_and_same_key_can_recover()
    {
        await using var postgres = new PostgreSqlBuilder("postgres:18.6").Build();
        await postgres.StartAsync();
        await using var source = NpgsqlDataSource.Create(postgres.GetConnectionString());
        await using var connection = await source.OpenConnectionAsync();
        await connection.ExecuteAsync(await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql")));
        await connection.ExecuteAsync("""
            CREATE FUNCTION fail_event_insert() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'Injected event insert failure'; END $$;
            CREATE TRIGGER fail_event BEFORE INSERT ON payment_events
            FOR EACH ROW EXECUTE FUNCTION fail_event_insert();
            """);
        var repo = new PaymentRepository(source);
        var trip = Guid.NewGuid();
        var key = Guid.NewGuid().ToString();
        await Assert.ThrowsAsync<PostgresException>(() => repo.ExecuteAsync(key, trip,
            PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow));
        Assert.Equal(0, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_operations"));
        Assert.Equal(0, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events"));
        await connection.ExecuteAsync("DROP TRIGGER fail_event ON payment_events");
        var result = await repo.ExecuteAsync(key, trip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        Assert.True(result.ProviderEffectOccurred);
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_operations"));
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events"));
    }
}
