using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.DependencyInjection;
using Trip.Application.Scheduling;

namespace Trip.Infrastructure.Execution;

public sealed class ScheduledRideOptions
{
    public const string SectionName = "Scheduling";

    // Off by default everywhere except the integration overlay. When disabled
    // the Rider endpoints still persist intent, but nothing dispatches it.
    public bool Enabled { get; set; }

    public int PollIntervalSeconds { get; set; } = 10;

    public void Validate()
    {
        if (PollIntervalSeconds is < 1 or > 3600)
        {
            throw new InvalidOperationException(
                "Scheduling:PollIntervalSeconds must be between 1 and 3600.");
        }
    }
}

// Polls for due PENDING rows and dispatches them through CreateRideHandler.
// Executes at startup and then on the configured cadence; each pass drains a
// bounded batch so a backlog cannot monopolize the process.
public sealed class ScheduledRideWorker(
    IServiceScopeFactory scopes,
    ScheduledRideOptions options,
    ILogger<ScheduledRideWorker> logger) : BackgroundService
{
    private const int MaxBatchPerPoll = 20;

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(options.PollIntervalSeconds));

        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                using var scope = scopes.CreateScope();
                var dispatcher = scope.ServiceProvider
                    .GetRequiredService<ScheduledRideDispatcher>();

                for (var dispatched = 0; dispatched < MaxBatchPerPoll; dispatched++)
                {
                    if (!await dispatcher.DispatchOnceAsync(DateTime.UtcNow, stoppingToken)
                        .ConfigureAwait(false))
                    {
                        break;
                    }
                }
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception ex)
            {
                logger.LogError(ex, "Scheduled ride poll failed; due rows will be retried.");
            }

            try
            {
                if (!await timer.WaitForNextTickAsync(stoppingToken).ConfigureAwait(false))
                {
                    return;
                }
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }
}
