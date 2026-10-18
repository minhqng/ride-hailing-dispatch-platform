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
        new("trip.driver.events.v1", EventsExchange, "driver.#", Critical: true),
        new("trip.matching.events.v1", EventsExchange, "matching.#", Critical: true),
        new("trip.payment.events.v1", EventsExchange, "payment.#", Critical: true),
        new("payment.commands.v1", CommandsExchange, "payment.#", Critical: true),
        new("notification.commands.v1", CommandsExchange, "notification.#", Critical: false),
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
                arguments: DeadLetterArguments(queue, dead), cancellationToken: cancellationToken);
            await channel.QueueBindAsync(queue.Name, queue.Exchange, queue.RoutingKey,
                cancellationToken: cancellationToken);
            // Consumers publish explicitly to retry after incrementing a bounded attempt counter.
            // Exhausted messages are rejected to .dead; there is no automatic retry loop.
            await channel.QueueDeclareAsync(queue.Name + ".retry", durable: true, exclusive: false, autoDelete: false,
                arguments: DeadLetterArguments(queue, queue.Name, RetryPolicy.Default.DelayMilliseconds), cancellationToken: cancellationToken);
        }
    }

    private static Dictionary<string, object?> DeadLetterArguments(QueueDeclaration queue, string destination, int? ttl = null)
    {
        var arguments = new Dictionary<string, object?> {
            ["x-queue-type"] = queue.Critical ? "quorum" : "classic",
            ["x-dead-letter-exchange"] = "", ["x-dead-letter-routing-key"] = destination
        };
        if (ttl.HasValue) arguments["x-message-ttl"] = ttl.Value;
        if (queue.Critical)
        {
            // Retain expired/rejected commands until their target confirms receipt.
            arguments["x-dead-letter-strategy"] = "at-least-once";
            arguments["x-overflow"] = "reject-publish";
        }
        return arguments;
    }

}

public sealed record ExchangeDeclaration(string Name, string Type, bool Durable);

public sealed record QueueDeclaration(string Name, string Exchange, string RoutingKey, bool Critical);
