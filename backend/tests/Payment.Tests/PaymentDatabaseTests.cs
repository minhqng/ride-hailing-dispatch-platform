using Payment.Domain;
using Payment.Persistence;

namespace Payment.Tests;

public sealed class PaymentDatabaseTests
{
    [Fact]
    public void Same_idempotency_key_replays_existing_result_and_conflicting_request_is_rejected()
    {
        var database = new PaymentDatabase();
        var tripId = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;

        var first = database.Execute("auth-trip", tripId, PaymentOperationType.Authorize,
            2599, "USD", PaymentProviderMode.Success, now);
        var duplicate = database.Execute("auth-trip", tripId, PaymentOperationType.Authorize,
            2599, "USD", PaymentProviderMode.Success, now.AddSeconds(1));
        var conflict = database.Execute("auth-trip", tripId, PaymentOperationType.Authorize,
            3000, "USD", PaymentProviderMode.Success, now.AddSeconds(2));

        Assert.Equal(PaymentCommandDisposition.Applied, first.Disposition);
        Assert.Equal(PaymentCommandDisposition.ExistingResult, duplicate.Disposition);
        Assert.Equal(first.OperationId, duplicate.OperationId);
        Assert.Equal(first.ProviderEffectId, duplicate.ProviderEffectId);
        Assert.Equal(PaymentCommandDisposition.Conflict, conflict.Disposition);
    }

    [Fact]
    public async Task PostgreSql_persists_payment_schema_and_unique_operation_key()
    {
        await using var postgres = new Testcontainers.PostgreSql.PostgreSqlBuilder("postgres:18.6")
            .WithDatabase("payment_db")
            .WithUsername("postgres")
            .WithPassword("payment-test")
            .Build();
        await postgres.StartAsync();
        await using (var admin = new Npgsql.NpgsqlConnection(postgres.GetConnectionString()))
        {
            await admin.OpenAsync();
            await using var setup = new Npgsql.NpgsqlCommand("CREATE ROLE payment_app LOGIN PASSWORD 'payment-test'; ALTER DATABASE payment_db OWNER TO payment_app", admin);
            await setup.ExecuteNonQueryAsync();
        }
        var ownedConnection = new Npgsql.NpgsqlConnectionStringBuilder(postgres.GetConnectionString()) { Username = "payment_app" }.ConnectionString;
        await using var dataSource = Npgsql.NpgsqlDataSource.Create(ownedConnection);
        var schema = await File.ReadAllTextAsync(Path.Combine(
            AppContext.BaseDirectory, "payment-schema.sql"));
        await using (var connection = await dataSource.OpenConnectionAsync())
        await using (var command = new Npgsql.NpgsqlCommand(schema, connection))
            await command.ExecuteNonQueryAsync();

        var repository = new PaymentRepository(dataSource);
        var tripId = Guid.NewGuid();
        var first = await repository.ExecuteAsync("auth-1", tripId, PaymentOperationType.Authorize,
            2599, "USD", PaymentProviderMode.TimeoutAfterEffect, DateTimeOffset.UtcNow);
        // A new repository/data source represents a restarted Payment process.
        await using var restartedSource = Npgsql.NpgsqlDataSource.Create(ownedConnection);
        var restarted = new PaymentRepository(restartedSource);
        var retries = await Task.WhenAll(Enumerable.Range(0, 12).Select(_ => restarted.ExecuteAsync(
            "auth-1", tripId, PaymentOperationType.Authorize, 2599, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow)));
        Assert.All(retries, replay => {
            Assert.Equal(first.OperationId, replay.OperationId);
            Assert.Equal(first.ProviderEffectId, replay.ProviderEffectId);
            Assert.Equal(PaymentCommandDisposition.ExistingResult, replay.Disposition);
        });
        var terminalResults = await Task.WhenAll(
            restarted.ExecuteAsync("capture", tripId, PaymentOperationType.Capture, 2599, "USD", PaymentProviderMode.Success,
                DateTimeOffset.UtcNow, authorizationOperationKey: "auth-1"),
            restarted.ExecuteAsync("void", tripId, PaymentOperationType.Void, 2599, "USD", PaymentProviderMode.Success,
                DateTimeOffset.UtcNow, authorizationOperationKey: "auth-1"));
        Assert.Single(terminalResults, x => x.Disposition == PaymentCommandDisposition.Applied);
        Assert.Single(terminalResults, x => x.Disposition == PaymentCommandDisposition.Conflict);
        Assert.Equal(2, (await restarted.ListAsync(CancellationToken.None)).Count);
        var freshTrip = Guid.NewGuid();
        var concurrentFirstAttempts = await Task.WhenAll(Enumerable.Range(0, 12).Select(_ => restarted.ExecuteAsync(
            "concurrent-auth", freshTrip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow)));
        Assert.Single(concurrentFirstAttempts, x => x.Disposition == PaymentCommandDisposition.Applied);
        Assert.Single(concurrentFirstAttempts.Select(x => x.ProviderEffectId).Distinct());
        var unknownTrip = Guid.NewGuid();
        var unknown = await restarted.ExecuteAsync("unknown", unknownTrip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.TimeoutBeforeEffect, DateTimeOffset.UtcNow);
        Assert.False(unknown.ProviderEffectOccurred);
        var resolved = await new PaymentRepository(dataSource).ExecuteAsync("unknown", unknownTrip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        Assert.False(resolved.ProviderEffectOccurred);
        Assert.Equal(unknown.OperationId, resolved.OperationId);
        var declinedTrip = Guid.NewGuid();
        var declined = await restarted.ExecuteAsync("declined", declinedTrip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Decline, DateTimeOffset.UtcNow);
        var declinedReplay = await new PaymentRepository(dataSource).ExecuteAsync("declined", declinedTrip,
            PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        Assert.Equal("PROVIDER_DECLINED", declinedReplay.ErrorCode);
        Assert.Equal(declined.ErrorCode, declinedReplay.ErrorCode);
        var captureTrip = Guid.NewGuid();
        await restarted.ExecuteAsync("pending-auth", captureTrip, PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        var pendingCapture = await restarted.ExecuteAsync("pending-capture", captureTrip, PaymentOperationType.Capture,
            1000, "USD", PaymentProviderMode.TimeoutBeforeEffect, DateTimeOffset.UtcNow, authorizationOperationKey: "pending-auth");
        Assert.Equal(PaymentOperationState.CapturePending, pendingCapture.State);
        var persisted = await new PaymentRepository(dataSource).GetAsync("pending-capture", CancellationToken.None);
        Assert.Equal(PaymentOperationState.CapturePending, persisted!.State);
        Assert.Equal("PROVIDER_OUTCOME_UNKNOWN", persisted.ProviderErrorCode);
        var captured = await restarted.ExecuteAsync("pending-capture", captureTrip, PaymentOperationType.Capture,
            1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow, authorizationOperationKey: "pending-auth");
        Assert.Equal(PaymentOperationState.CapturePending, captured.State);
        Assert.Equal("PROVIDER_OUTCOME_UNKNOWN", captured.ErrorCode);
        // Upgrade an existing W4 database rather than testing fresh tables only.
        await using (var connection = await dataSource.OpenConnectionAsync())
        {
            await using var drop = new Npgsql.NpgsqlCommand("ALTER TABLE payment_operations DROP COLUMN provider_error_code", connection);
            await drop.ExecuteNonQueryAsync();
            for (var attempt = 0; attempt < 2; attempt++)
            {
                await using var upgrade = new Npgsql.NpgsqlCommand(schema, connection);
                await upgrade.ExecuteNonQueryAsync();
            }
        }
        Assert.Equal("PROVIDER_DECLINED", (await restarted.GetAsync("declined", CancellationToken.None))!.ProviderErrorCode);



    }
}
