using Dapper;
using Npgsql;
using Payment.Domain;
using Payment.Persistence;
using Testcontainers.PostgreSql;

namespace Payment.Tests;

public sealed class PaymentFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    public NpgsqlDataSource Source { get; private set; } = null!;
    public async Task InitializeAsync()
    {
        await _postgres.StartAsync();
        Source = NpgsqlDataSource.Create(_postgres.GetConnectionString());
        await using var command = Source.CreateCommand(await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql")));
        await command.ExecuteNonQueryAsync();
    }
    public async Task DisposeAsync() { await Source.DisposeAsync(); await _postgres.DisposeAsync(); }
}

public sealed class PaymentConcurrencyTests(PaymentFixture fixture) : IClassFixture<PaymentFixture>
{
    [Theory]
    [InlineData(10, PaymentOperationType.Authorize)]
    [InlineData(50, PaymentOperationType.Authorize)]
    [InlineData(100, PaymentOperationType.Authorize)]
    [InlineData(10, PaymentOperationType.Capture)]
    [InlineData(50, PaymentOperationType.Capture)]
    [InlineData(100, PaymentOperationType.Capture)]
    [InlineData(10, PaymentOperationType.Void)]
    [InlineData(50, PaymentOperationType.Void)]
    [InlineData(100, PaymentOperationType.Void)]
    public async Task Concurrent_commands_have_one_persisted_operation_and_event(int count, PaymentOperationType type)
    {
        var repo = new PaymentRepository(fixture.Source);
        var trip = Guid.NewGuid(); var key = Guid.NewGuid().ToString(); var auth = key + "-auth";
        if (type != PaymentOperationType.Authorize)
            await repo.ExecuteAsync(auth, trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        var ready = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var arrived = 0;
        var calls = Enumerable.Range(0, count).Select(async _ => {
            if (Interlocked.Increment(ref arrived) == count) ready.SetResult();
            await release.Task;
            return await repo.ExecuteAsync(key, trip, type, 1000, "USD", PaymentProviderMode.Success,
                DateTimeOffset.UtcNow, authorizationOperationKey: type == PaymentOperationType.Authorize ? null : auth);
        }).ToArray();
        await ready.Task.WaitAsync(TimeSpan.FromSeconds(10)); release.SetResult();
        var results = await Task.WhenAll(calls);
        Assert.Single(results, x => x.Disposition == PaymentCommandDisposition.Applied);
        Assert.Single(results.Select(x => x.ProviderEffectId).Distinct());
        await using var connection = await fixture.Source.OpenConnectionAsync();
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_operations WHERE operation_key=@key", new { key }));
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_events WHERE operation_id=@id", new { id = results[0].OperationId }));
        var replay = await repo.ExecuteAsync(key, trip, type, 999, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        Assert.Equal(PaymentCommandDisposition.Conflict, replay.Disposition);
    }

    [Theory]
    [InlineData(PaymentProviderMode.TimeoutBeforeEffect, "PENDING", false)]
    [InlineData(PaymentProviderMode.TimeoutAfterEffect, "AUTHORIZED", true)]
    public async Task Reconcile_is_read_only_and_retry_keeps_operation_identity(PaymentProviderMode mode, string outcome, bool effect)
    {
        var repo = new PaymentRepository(fixture.Source); var key = Guid.NewGuid().ToString(); var trip = Guid.NewGuid();
        var first = await repo.ExecuteAsync(key, trip, PaymentOperationType.Authorize, 1000, "USD", mode, DateTimeOffset.UtcNow);
        var restarted = new PaymentRepository(fixture.Source);
        var reconciled = await restarted.ReconcileAsync(key);
        Assert.Equal(outcome, reconciled.Outcome); Assert.Equal(effect, reconciled.Result!.ProviderEffectOccurred);
        var retried = await restarted.RetryAsync(key, PaymentProviderMode.Success);
        Assert.Equal(first.OperationId, retried!.OperationId);
        Assert.True(retried.ProviderEffectOccurred);
        Assert.Equal("NOT_FOUND", (await restarted.ReconcileAsync(Guid.NewGuid().ToString())).Outcome);
    }
}
