using Dapper;
using Payment.Domain;
using Payment.Persistence;
using Testcontainers.PostgreSql;

namespace Payment.Tests;

/// <summary>
/// Leader-owned proof for C-W06 F-02: Authorize explicit RetryAsync must be bounded.
/// Mirrors Capture_retry_budget_survives_restart_and_concurrent_retries.
/// RED on pre-repair code (Authorizing loops forever), GREEN after fix.
/// </summary>
public sealed class PaymentAuthorizeBudgetTests(PaymentFixture fixture) : IClassFixture<PaymentFixture>
{
    [Theory]
    [InlineData(PaymentProviderMode.TimeoutBeforeEffect)]
    [InlineData(PaymentProviderMode.Transient503)]
    public async Task Authorize_retry_budget_exhausts_to_requires_review(PaymentProviderMode failure)
    {
        var repo = new PaymentRepository(fixture.Source);
        var trip = Guid.NewGuid();
        var key = Guid.NewGuid().ToString("N");
        await repo.ExecuteAsync(key, trip, PaymentOperationType.Authorize, 1000, "USD", failure, DateTimeOffset.UtcNow);

        var restarted = new PaymentRepository(fixture.Source);
        // 100 concurrent explicit retries with the same failure must not spin forever.
        await Task.WhenAll(Enumerable.Range(0, 100).Select(_ => restarted.RetryAsync(key, failure)));

        var saved = (await new PaymentRepository(fixture.Source).GetAsync(key, CancellationToken.None))!;
        Assert.Equal(PaymentOperation.MaxAuthorizeAttempts, saved.AttemptCount);
        Assert.Equal(PaymentOperationState.RequiresReview, saved.State);
        Assert.False(saved.ProviderEffectOccurred);

        // Exhausted budget: same-key replay and reconciliation return durable result, no new effect.
        var replay = await restarted.RetryAsync(key, PaymentProviderMode.Success);
        Assert.Equal(saved.CurrentResult(), replay);
        Assert.Equal(saved.AttemptCount, (await restarted.GetAsync(key, CancellationToken.None))!.AttemptCount);
        Assert.Equal("REQUIRES_REVIEW", (await restarted.ReconcileAsync(key)).Outcome);

        await using var connection = await fixture.Source.OpenConnectionAsync();
        Assert.Equal(1, await connection.ExecuteScalarAsync<int>(
            "SELECT count(*) FROM payment_events WHERE operation_id=@id AND message_type='PaymentRequiresReview'", new { id = saved.Id }));
    }
}
