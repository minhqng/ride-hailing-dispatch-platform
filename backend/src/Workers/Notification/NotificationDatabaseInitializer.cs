using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Npgsql;

namespace Notification;

public sealed class NotificationDatabaseInitializer(
    NpgsqlDataSource dataSource,
    IHostEnvironment environment,
    ILogger<NotificationDatabaseInitializer> logger) : IHostedService
{
    public async Task StartAsync(CancellationToken cancellationToken)
    {
        if (!environment.IsDevelopment() && !environment.IsEnvironment("Testing"))
        {
            logger.LogInformation("Notification auto schema initialization skipped outside Development/Testing.");
            return;
        }
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        var sql = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "notification-schema.sql"), cancellationToken);
        await using var command = new NpgsqlCommand(sql, connection);
        await command.ExecuteNonQueryAsync(cancellationToken);
        logger.LogInformation("Notification delivery schema initialized in the owned notification database.");
    }

    public Task StopAsync(CancellationToken cancellationToken) => Task.CompletedTask;
}
