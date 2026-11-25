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
        new("notification.events.v1", EventsExchange, "trip.#", Critical: false),
        new("trip.driver.events.v1", EventsExchange, "driver.#", Critical: true),
        new("trip.matching.events.v1", EventsExchange, "matching.#", Critical: true),
        new("matching.commands.v1", CommandsExchange, "matching.#", Critical: true),
        // Ordinary matching admission is owned by Matching's intake consumer.
        // It deliberately avoids the matching.* prefix so an ordinary ride can
        // never accumulate in the replacement-only command queue when rescue
        // transport is disabled. Replacement keeps matching.ride-requested.
        new("matching.intake.v1", CommandsExchange, "ride.requested", Critical: true),
        // Trip cancellation evidence is its own durable stream: it applies to
        // ordinary and replacement rounds and must not accumulate in either
        // mode's request queue when that mode is disabled.
        new("matching.cancellation.v1", CommandsExchange, "ride.matching-cancelled", Critical: true),
        new("trip.payment.events.v1", EventsExchange, "payment.#", Critical: true),
        new("notification.commands.v1", CommandsExchange, "notification.#", Critical: false)
    ];

    /// <summary>Owned queues plus the failure destinations declared by this topology.</summary>
    public static IReadOnlyList<string> AllQueueNames { get; } = Queues
        .SelectMany(queue => QueueFamily(queue.Name))
        .ToArray();

    /// <summary>A root queue and the failure destinations declared beside it.</summary>
    public static IReadOnlyList<string> QueueFamily(string queue)
    {
        if (string.IsNullOrWhiteSpace(queue)) throw new ArgumentException("Queue is required.", nameof(queue));
        if (!Queues.Any(declaration => declaration.Name == queue))
            throw new ArgumentException("Unknown owned queue.", nameof(queue));
        return [queue, queue + ".retry", queue + ".dead", queue + ".reconcile", queue + ".rejected"];
    }

    /// <summary>
    /// Declares the default topology, preserving the positional cancellation-token contract.
    /// Configured failure routing should use FailureRouter.CreateAsync, which declares
    /// topology with the same effective policy used to bound retries.
    /// </summary>
    public static Task DeclareAsync(IChannel channel, CancellationToken cancellationToken = default) =>
        DeclareAsync(channel, RetryPolicy.Default, cancellationToken);

    /// <summary>
    /// Declares durable integration queues with the supplied retry delay.
    /// </summary>
    /// <remarks>
    /// Queue-argument immutability: RabbitMQ cannot alter queue arguments on
    /// an existing queue, even when empty. A different retry delay fails with
    /// PRECONDITION_FAILED (406), leaving queued messages and their timers intact.
    /// Changing delay requires an owner-coordinated migration; see infra/rabbitmq/README.md.
    /// This declaration never deletes or recreates queues.
    /// </remarks>
    public static async Task DeclareAsync(IChannel channel, RetryPolicy retryPolicy, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(channel);
        ArgumentNullException.ThrowIfNull(retryPolicy);
        var policy = retryPolicy;
        policy.Validate();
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
                arguments: DeadLetterArguments(queue, queue.Name, policy.DelayMilliseconds), cancellationToken: cancellationToken);
        }
    }

    /// <summary>
    /// Effective declaration arguments for one owned queue. Internal so the
    /// topology contract test can assert quorum/replication intent without a
    /// live broker; runtime declaration still goes through <see cref="DeclareAsync"/>.
    /// </summary>
    internal static Dictionary<string, object?> DeadLetterArguments(QueueDeclaration queue, string destination, int? ttl = null)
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
