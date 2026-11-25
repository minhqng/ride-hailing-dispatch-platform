using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public sealed class TripDriverDispatch(DbContextOptions<TripDbContext> options, DriverAuthorityClient driver)
{
    public async Task<string> DispatchAsync(Guid operationId, CancellationToken ct, string kind = "Complete")
    {
        await using var db = new TripDbContext(options);
        var op = await db.DriverOperations.AsNoTracking().SingleAsync(x => x.Kind == kind && x.OperationId == operationId, ct);
        if (op.Status != "PENDING") return op.Status;
        var command = JsonSerializer.Deserialize<DriverRuntimeCommand>(op.CommandJson) ?? throw new InvalidOperationException("Missing durable command.");
        // HTTP occurs outside any Trip transaction. Concurrent pumps send exactly
        // the same request; Driver's receipt arbitrates the single business effect.
        var result = await driver.ExecuteAsync(op.Kind, command, ct);
        // A Start conflict after the Trip committed IN_PROGRESS must stay
        // retryable: a terminal review marker would leave the Driver RESERVED
        // while the Trip can never complete. Completion conflicts are terminal
        // because a completed Trip has no forward transition to retry.
        var status = result.Outcome is "Applied" or "Replay" ? "CONFIRMED"
            : result.Outcome == "Conflict" && kind == "Complete" ? "REQUIRES_REVIEW" : "PENDING";
        await db.DriverOperations.Where(x => x.Kind == kind && x.OperationId == operationId && x.Status == "PENDING")
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.Status, status).SetProperty(x => x.LastOutcome, result.Outcome)
                .SetProperty(x => x.Attempts, x => x.Attempts + 1).SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddSeconds(5)), ct);
        return status;
    }

    public async Task DrainOnceAsync(CancellationToken ct)
    {
        await using var db = new TripDbContext(options);
        // CleanupExecutor is the sole retry owner for Release obligations.
        var ids = await db.DriverOperations.Where(x => (x.Kind == "Complete" || x.Kind == "Start") && x.Status == "PENDING" && x.NextAttemptAt <= DateTime.UtcNow)
            .OrderBy(x => x.CreatedAt).Select(x => new { x.Kind, x.OperationId }).Take(20).ToListAsync(ct);
        foreach (var op in ids) await DispatchAsync(op.OperationId, ct, op.Kind);
    }
}

public sealed class TripDriverRecovery(IServiceScopeFactory scopes, ILogger<TripDriverRecovery> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(5));
        try
        {
            do
            {
                try
                {
                    using var scope = scopes.CreateScope();
                    await scope.ServiceProvider.GetRequiredService<TripDriverDispatch>().DrainOnceAsync(stoppingToken);
                }
                catch (Exception) when (!stoppingToken.IsCancellationRequested)
                { logger.LogWarning("Driver recovery unavailable; durable operations retained."); }
            } while (await timer.WaitForNextTickAsync(stoppingToken));
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { }
    }
}
