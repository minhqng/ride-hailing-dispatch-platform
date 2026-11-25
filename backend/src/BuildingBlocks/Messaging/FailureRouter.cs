using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using RabbitMQ.Client;

namespace RideHailing.Messaging;

// A failure is transferred durably before the caller ACKs the original. If this
// method throws, the owner must close the consumer channel without ACK/requeue.
public sealed class FailureRouter : IAsyncDisposable
{
    private readonly IChannel _publisher;
    private readonly SemaphoreSlim _gate = new(1);
    private readonly RetryPolicy _policy;
    private FailureRouter(IChannel publisher, RetryPolicy policy) { _publisher = publisher; _policy = policy; }
    public static async Task<FailureRouter> CreateAsync(IConnection connection, RetryPolicy? policy = null,
        CancellationToken cancellationToken = default, bool declareTopology = true)
    {
        policy ??= RetryPolicy.Default; policy.Validate();
        var publisher = await connection.CreateChannelAsync(new CreateChannelOptions(true, true), cancellationToken);
        try
        {
            // Resolve policy once for topology and attempt decisions. A queue with a
            // different immutable TTL must fail startup before any original is ACKed.
            // A reconnecting test consumer may pass false after its owning host has
            // already proved the durable topology exists.
            if (declareTopology)
                await RabbitTopologyV1.DeclareAsync(publisher, policy, cancellationToken);
            return new(publisher, policy);
        }
        catch
        {
            await publisher.DisposeAsync();
            throw;
        }
    }
    public static int Attempt(IReadOnlyBasicProperties properties)
    {
        if (properties.Headers?.TryGetValue("rh-attempt", out var value) != true) return 1;
        return value switch { int n when n > 0 => n, long n when n > 0 && n <= int.MaxValue => (int)n,
            _ => int.MaxValue };
    }
    // A free-text reason is allowlisted metadata, but an exception message can
    // still echo user input. Redact PIN-like numeric sequences before the
    // bounded diagnostic reaches broker headers (C-W12-M02 secrecy sink).
    private static readonly Regex PinLikeNumbers = new(
        @"(?<!\d)\d{4,8}(?!\d)", RegexOptions.Compiled | RegexOptions.CultureInvariant);

    // Bounded diagnostic reason; never splits a surrogate pair.
    private static string Bounded(string reason)
    {
        reason = PinLikeNumbers.Replace(reason, "[REDACTED]");
        var length = Math.Min(reason.Length, 64);
        if (length > 0 && char.IsHighSurrogate(reason[length - 1])) length--;
        return reason[..length];
    }
    public async Task<FailureAction> TransferAsync(string sourceQueue, ReadOnlyMemory<byte> body,
        IReadOnlyBasicProperties properties, FailureMetadata failure, CancellationToken cancellationToken = default)
    {
        if (!RabbitTopologyV1.Queues.Any(q => q.Name == sourceQueue)) throw new ArgumentException("Unknown owned queue.");
        var action = _policy.Decide(failure.FailureClass, failure.Attempt);
        if (action == FailureAction.Acknowledge) return action;
        var destination = sourceQueue + (action switch {
            FailureAction.Retry => ".retry", FailureAction.Reconcile => ".reconcile",
            FailureAction.Reject => ".rejected", _ => ".dead" });
        // Only allowlisted metadata is copied; exception messages and arbitrary
        // application headers cannot leak into error telemetry.
        var headers = new Dictionary<string, object?> {
            ["rh-attempt"] = action == FailureAction.Retry ? failure.Attempt + 1 : failure.Attempt,
            ["rh-failure-class"] = failure.FailureClass.ToString(),
            ["rh-first-failure"] = failure.FirstFailure.ToString("O", CultureInfo.InvariantCulture),
            ["rh-last-failure"] = failure.LastFailure.ToString("O", CultureInfo.InvariantCulture),
            ["rh-schema-version"] = failure.SchemaVersion,
            ["rh-message-id"] = failure.MessageId
        };
        if (!string.IsNullOrWhiteSpace(failure.Reason))
            headers["rh-failure-reason"] = Bounded(failure.Reason);
        foreach (var name in new[] { TraceContextHeaders.TraceParent, TraceContextHeaders.TraceState })
            if (properties.Headers?.TryGetValue(name, out var value) == true) headers[name] = value;
        var outgoing = new BasicProperties { Persistent = true, ContentType = "application/json",
            // Keep the original transport identity, including absence. Filling a
            // missing ID would silently repair rejected input during redrive.
            MessageId = properties.MessageId, Type = failure.MessageType, CorrelationId = failure.CorrelationId, Headers = headers };
        await _gate.WaitAsync(cancellationToken);
        try { await _publisher.BasicPublishAsync("", destination, mandatory: true, outgoing, body, cancellationToken); }
        finally { _gate.Release(); }
        var tags = new[]
        {
            new KeyValuePair<string, object?>("messaging.destination.name", sourceQueue),
            new KeyValuePair<string, object?>("messaging.failure.class", failure.FailureClass.ToString())
        };
        if (action == FailureAction.Retry) MessagingMetrics.Retry.Add(1, tags);
        if (action == FailureAction.DeadLetter) MessagingMetrics.DeadLetter.Add(1, tags);
        return action;
    }
    public async ValueTask DisposeAsync() { await _publisher.DisposeAsync(); _gate.Dispose(); }
}
