namespace Notification;

public sealed class Worker(ILogger<Worker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        while (!stoppingToken.IsCancellationRequested)
        {
            await File.WriteAllTextAsync(Path.Combine(Path.GetTempPath(), "notification-heartbeat"), "ready", stoppingToken);
            logger.LogDebug("Notification worker idle; durable broker consumer is scheduled for W8/W9.");
            await Task.Delay(1000, stoppingToken);
        }
    }
}
