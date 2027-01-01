using Matching.Infrastructure.Persistence;
using DriverMatchingRelay;
using Microsoft.EntityFrameworkCore;

namespace Matching.Messaging;

public sealed class MatchingOutboxWorker(MatchingOutboxRelay relay, IsolatedRelayOptions options,
    IsolatedRelayHealth health, IIsolatedRelayPublisher publisher, ILogger<MatchingOutboxWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        try
        {
            string? previous = null;
            while (!stoppingToken.IsCancellationRequested)
            {
                await relay.RunOnceAsync(stoppingToken);
                health.Status = relay.Status;
                if (relay.Status != previous && relay.Status is not ("Confirmed" or "idle"))
                    logger.LogWarning("Isolated relay status {Status}; excluded {Excluded}", relay.Status, relay.LastExcluded);
                previous = relay.Status;
                await Task.Delay(options.PollMilliseconds, stoppingToken);
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { }
        finally
        {
            health.Status = "stopping";
            try { await publisher.DisposeAsync(); health.Status = "stopped"; }
            catch { health.Status = "cleanup-failed"; throw; }
        }
    }

    public override async Task StopAsync(CancellationToken cancellationToken)
    {
        health.Status = "stopping";
        using var drain = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        drain.CancelAfter(TimeSpan.FromSeconds(options.StopSeconds));
        await base.StopAsync(drain.Token);
        // BackgroundService suppresses cancellation from its wait. Successful return
        // here requires execution, including its owned transport cleanup, to finish.
        if (ExecuteTask is not null && !ExecuteTask.IsCompleted)
        {
            health.Status = "stop-incomplete";
            logger.LogWarning("Isolated relay stop deadline expired; worker still owns transport cleanup");
            throw new OperationCanceledException("Isolated relay graceful shutdown is incomplete.", drain.Token);
        }
        if (ExecuteTask is not null) await ExecuteTask;
    }
}

public static class MatchingRelayRegistration
{
    public static void AddMatchingIsolatedRelay(this WebApplicationBuilder builder, bool databaseConfigured)
    {
        var options = builder.Configuration.GetSection("IsolatedOutboxRelay").Get<IsolatedRelayOptions>() ?? new();
        if (!options.Enabled) return;
        options.Validate(builder.Environment.EnvironmentName, MatchingRelayEligibility.OwnedEvents);
        if (!databaseConfigured) throw new InvalidOperationException("Isolated relay requires its owned database.");
        builder.Services.Configure<HostOptions>(host => host.ShutdownTimeout = TimeSpan.FromSeconds(options.StopSeconds));
        builder.Services.AddSingleton(options);
        builder.Services.AddSingleton<IsolatedRelayHealth>();
        builder.Services.AddSingleton<IIsolatedRelayPublisher, IsolatedRelayPublisher>();
        builder.Services.AddSingleton(sp =>
        {
            var persistence = new DbContextOptionsBuilder<MatchingDbContext>()
                .UseNpgsql(builder.Configuration.GetConnectionString(MatchingDbContext.ConnectionStringName)).Options;
            return new MatchingOutboxStore(persistence,
                sp.GetRequiredService<TimeProvider>(), new(options.MaxAttempts, TimeSpan.FromSeconds(options.LeaseSeconds), TimeSpan.FromSeconds(options.RetrySeconds)));
        });
        builder.Services.AddSingleton(sp => new MatchingOutboxRelay(sp.GetRequiredService<MatchingOutboxStore>(),
            sp.GetRequiredService<IIsolatedRelayPublisher>(), options, builder.Environment.EnvironmentName, sp.GetRequiredService<TimeProvider>()));
        builder.Services.AddHostedService<MatchingOutboxWorker>();
    }
}
