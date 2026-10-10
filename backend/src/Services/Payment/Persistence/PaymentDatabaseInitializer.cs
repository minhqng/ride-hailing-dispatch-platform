using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Npgsql;

namespace Payment.Persistence;

public sealed class PaymentDatabaseInitializer(
    NpgsqlDataSource dataSource,
    IHostEnvironment environment,
    ILogger<PaymentDatabaseInitializer> logger) : IHostedService
{
    public async Task StartAsync(CancellationToken cancellationToken)
    {
        if (!environment.IsDevelopment() && !environment.IsEnvironment("Testing"))
        {
            logger.LogInformation("Payment auto schema initialization skipped outside Development/Testing.");
            return;
        }

        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var command = new NpgsqlCommand(
            await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql"), cancellationToken),
            connection);
        await command.ExecuteNonQueryAsync(cancellationToken);
        logger.LogInformation("Payment schema initialized in the owned payment database.");
    }

    public Task StopAsync(CancellationToken cancellationToken) => Task.CompletedTask;
}
