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
    [Theory]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentOperationType.Void, PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentOperationType.Authorize, PaymentProviderMode.TimeoutAfterEffect)]
    [InlineData(PaymentOperationType.Capture, PaymentProviderMode.TimeoutAfterEffect)]
    [InlineData(PaymentOperationType.Void, PaymentProviderMode.TimeoutAfterEffect)]
    public async Task Concurrent_recovery_and_reconcile_preserve_one_effect(PaymentOperationType type, PaymentProviderMode mode)
    {
        var repo = new PaymentRepository(fixture.Source);
        var key = Guid.NewGuid().ToString();
        var trip = Guid.NewGuid();
        var auth = key + "-auth";
        if (type != PaymentOperationType.Authorize)
            await repo.ExecuteAsync(auth, trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        var first = await repo.ExecuteAsync(key, trip, type, 1000, "USD", mode, DateTimeOffset.UtcNow,
            authorizationOperationKey: type == PaymentOperationType.Authorize ? null : auth);
        var before = (await repo.GetAsync(key, CancellationToken.None))!;
        for (var i = 0; i < 3; i++) await repo.ReconcileAsync(key);
        var after = (await repo.GetAsync(key, CancellationToken.None))!;
        Assert.Equal(before.UpdatedAt, after.UpdatedAt);
        Assert.Equal(before.CurrentResult(), after.CurrentResult());
        var gate = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var tasks = Enumerable.Range(0, 100).Select(async _ => {
            await gate.Task;
            return (await repo.RetryAsync(key, PaymentProviderMode.Success))!;
        }).ToArray();
        gate.SetResult();
        var results = await Task.WhenAll(tasks).WaitAsync(TimeSpan.FromSeconds(60));
        Assert.All(results, result => { Assert.Equal(first.OperationId, result.OperationId); Assert.True(result.ProviderEffectOccurred); });
        Assert.Single(results.Select(x => x.ProviderEffectId).Distinct());
        Assert.Equal(mode == PaymentProviderMode.TimeoutBeforeEffect ? 1 : 0,
            results.Count(x => x.Disposition == PaymentCommandDisposition.Applied));
        await using var connection = await fixture.Source.OpenConnectionAsync();
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>("SELECT count(*) FROM payment_operations WHERE operation_key=@key", new { key }));
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>(
            "SELECT count(*) FROM payment_events WHERE operation_id=@id AND message_type=@name",
            new { id = first.OperationId, name = type switch { PaymentOperationType.Authorize => "PaymentAuthorized", PaymentOperationType.Capture => "PaymentCaptured", _ => "PaymentVoided" } }));
    }

    [Theory]
    [InlineData(PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentProviderMode.Transient503)]
    [InlineData(PaymentProviderMode.Decline)]
    public async Task Capture_retry_budget_survives_restart_and_concurrent_retries(PaymentProviderMode failure)
    {
        var repo = new PaymentRepository(fixture.Source);
        var trip = Guid.NewGuid(); var key = Guid.NewGuid().ToString(); var auth = key + "-auth";
        await repo.ExecuteAsync(auth, trip, PaymentOperationType.Authorize, 1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);
        await repo.ExecuteAsync(key, trip, PaymentOperationType.Capture, 1000, "USD", failure, DateTimeOffset.UtcNow,
            authorizationOperationKey: auth);
        var restarted = new PaymentRepository(fixture.Source);
        await Task.WhenAll(Enumerable.Range(0, 100).Select(_ => restarted.RetryAsync(key, failure)));
        var saved = (await new PaymentRepository(fixture.Source).GetAsync(key, CancellationToken.None))!;
        Assert.Equal(PaymentOperation.MaxCaptureAttempts, saved.AttemptCount);
        Assert.Equal(PaymentOperationState.RequiresReview, saved.State);
        Assert.False(saved.ProviderEffectOccurred);
        var replay = await restarted.RetryAsync(key, PaymentProviderMode.Success);
        Assert.Equal(saved.CurrentResult(), replay);
        Assert.Equal(saved.AttemptCount, (await restarted.GetAsync(key, CancellationToken.None))!.AttemptCount);
        Assert.Equal("REQUIRES_REVIEW", (await restarted.ReconcileAsync(key)).Outcome);
        await using var connection = await fixture.Source.OpenConnectionAsync();
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>(
            "SELECT count(*) FROM payment_events WHERE operation_id=@id AND message_type='PaymentRequiresReview'", new { id = saved.Id }));
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>(
            "SELECT count(*) FROM payment_events WHERE operation_id=@id AND message_type='PaymentCapturePending'", new { id = saved.Id }));
    }

}
