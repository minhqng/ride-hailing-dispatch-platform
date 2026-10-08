namespace RideHailing.Messaging;

using RabbitMQ.Client;

/// <summary>
/// Versioned core topology contract. Business consumers extend it in their
/// owning services; this bootstrap declares only durable integration roots.
/// </summary>
public static class RabbitTopologyV1
{
    public const string Version = "v1";
    public const string EventsExchange = "ride.events.v1";
    public const string CommandsExchange = "ride.commands.v1";

    public static IReadOnlyList<ExchangeDeclaration> Exchanges { get; } =
    [
        new(EventsExchange, "topic", Durable: true),
        new(CommandsExchange, "topic", Durable: true)
    ];

    public static IReadOnlyList<QueueDeclaration> Queues { get; } =
    [
        new("payment.commands.v1", CommandsExchange, "payment.#", Critical: true),
        new("notification.events.v1", EventsExchange, "trip.#", Critical: false)
    ];

    /// <summary>Idempotently declares core exchanges using RabbitMQ.Client 7.x.</summary>
    public static async Task DeclareAsync(IChannel channel, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(channel);
        foreach (var exchange in Exchanges)
        {
            await channel.ExchangeDeclareAsync(
                exchange: exchange.Name,
                type: exchange.Type,
                durable: exchange.Durable,
                autoDelete: false,
                arguments: null,
                noWait: false,
                cancellationToken: cancellationToken);
        }
        foreach (var queue in Queues)
        {
            var dead = queue.Name + ".dead";
            foreach (var suffix in new[] { ".reconcile", ".rejected" })
                await channel.QueueDeclareAsync(queue.Name + suffix, durable: true, exclusive: false, autoDelete: false,
                    arguments: new Dictionary<string, object?> { ["x-queue-type"] = queue.Critical ? "quorum" : "classic" },
                    cancellationToken: cancellationToken);
            await channel.QueueDeclareAsync(dead, durable: true, exclusive: false, autoDelete: false,
                arguments: new Dictionary<string, object?> { ["x-queue-type"] = queue.Critical ? "quorum" : "classic" },
                cancellationToken: cancellationToken);
            await channel.QueueDeclareAsync(queue.Name, durable: true, exclusive: false, autoDelete: false,
                arguments: new Dictionary<string, object?> {
                    ["x-queue-type"] = queue.Critical ? "quorum" : "classic",
                    ["x-dead-letter-exchange"] = "", ["x-dead-letter-routing-key"] = dead
                }, cancellationToken: cancellationToken);
            await channel.QueueBindAsync(queue.Name, queue.Exchange, queue.RoutingKey,
                cancellationToken: cancellationToken);
            // Consumers publish explicitly to retry after incrementing a bounded attempt counter.
            // Exhausted messages are rejected to .dead; there is no automatic retry loop.
            await channel.QueueDeclareAsync(queue.Name + ".retry", durable: true, exclusive: false, autoDelete: false,
                arguments: new Dictionary<string, object?> {
                    ["x-queue-type"] = queue.Critical ? "quorum" : "classic",
                    ["x-message-ttl"] = RetryPolicy.Default.DelayMilliseconds,
                    ["x-dead-letter-exchange"] = "", ["x-dead-letter-routing-key"] = queue.Name
                }, cancellationToken: cancellationToken);
        }
    }
}

public sealed record ExchangeDeclaration(string Name, string Type, bool Durable);

public sealed record QueueDeclaration(string Name, string Exchange, string RoutingKey, bool Critical);
