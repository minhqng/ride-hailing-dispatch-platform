using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using RabbitMQ.Client;
using RabbitMQ.Client.Events;

namespace RideHailing.Messaging;

public sealed class MessageHandlingException(FailureClass failure, string? reason = null)
    : Exception(reason ?? "Classified message handling failure.")
{
    public FailureClass Failure { get; } = failure;
    public string? Reason { get; } = reason;
}

public static class ManualAckConsumer
{
    // handler must finish its durable transaction before returning. No automatic
    // transaction or dedup is implied: the business owner implements both locally.
    public static async Task RunAsync<T>(IConnection connection, string queue,
        Func<MessageEnvelopeV1<T>, CancellationToken, Task> handler, CancellationToken cancellationToken,
        Action? onAcknowledged = null, Action? onSubscribed = null, FaultPointProvider? faults = null,
        bool declareTopology = true)
    {
        if (!RabbitTopologyV1.Queues.Any(x => x.Name == queue)) throw new ArgumentException("Unknown owned queue.");
        using var stopping = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        await using var channel = await connection.CreateChannelAsync(cancellationToken: cancellationToken);
        await using var failures = await FailureRouter.CreateAsync(connection,
            cancellationToken: cancellationToken, declareTopology: declareTopology);
        var completion = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await channel.BasicQosAsync(0, RetryPolicy.Default.Prefetch, false, cancellationToken);
        var consumer = new AsyncEventingBasicConsumer(channel);
        consumer.ShutdownAsync += (_, _) => { completion.TrySetException(new IOException("Consumer channel closed.")); stopping.Cancel(); return Task.CompletedTask; };
        consumer.UnregisteredAsync += (_, _) => { completion.TrySetException(new IOException("Consumer registration cancelled.")); stopping.Cancel(); return Task.CompletedTask; };
        consumer.ReceivedAsync += async (_, delivery) =>
        {
            MessagingMetrics.RecordConsumerDelivery(queue, delivery.Redelivered);
            var body = delivery.Body.ToArray();
            MessageEnvelopeV1<T>? message = null;
            var handlerCommitted = false;
            var started = Stopwatch.GetTimestamp();
            var outcome = "unknown";
            try
            {
                stopping.Token.ThrowIfCancellationRequested();
                var headers = new Dictionary<string, string?>();
                foreach (var name in new[] { TraceContextHeaders.TraceParent, TraceContextHeaders.TraceState })
                    if (delivery.BasicProperties.Headers?.TryGetValue(name, out var value) == true)
                        headers[name] = value is byte[] bytes ? Encoding.UTF8.GetString(bytes) : value as string;
                using var span = MessagingTrace.Source.StartActivity("messaging.process", ActivityKind.Consumer, TraceContextHeaders.Extract(headers));
                span?.SetTag("messaging.system", "rabbitmq");
                try
                {
                    message = JsonSerializer.Deserialize<MessageEnvelopeV1<T>>(body, new JsonSerializerOptions(JsonSerializerDefaults.Web));
                    if (message is null) throw new JsonException();
                    message.Validate();
                    if (delivery.BasicProperties.MessageId != message.MessageId.ToString("D")) throw new JsonException();
                }
                catch (Exception ex) when (ex is JsonException or ArgumentException)
                { throw new MessageHandlingException(FailureClass.PermanentSchema); }
                if (FailureRouter.Attempt(delivery.BasicProperties) > RetryPolicy.Default.MaxAttempts)
                    throw new MessageHandlingException(FailureClass.PermanentSchema);
                await handler(message, stopping.Token);
                handlerCommitted = true;
                if (faults is not null) await faults.HitAsync(FaultPointProvider.AfterCommitBeforeAck, stopping.Token);
                stopping.Token.ThrowIfCancellationRequested();
                await channel.BasicAckAsync(delivery.DeliveryTag, false, stopping.Token);
                MessagingMetrics.Acknowledged.Add(1, QueueTag(queue));
                outcome = "ack";
                onAcknowledged?.Invoke();
            }
            catch (OperationCanceledException) when (stopping.IsCancellationRequested) { outcome = "cancelled"; }
            catch (Exception error) when (handlerCommitted)
            {
                // An ACK/observer failure cannot undo the business commit. Stop
                // this channel; any redelivery retains the original identity.
                outcome = "post_commit_failure";
                completion.TrySetException(error);
                stopping.Cancel();
            }
            catch (Exception error)
            {
                MessagingMetrics.ProcessFailed.Add(1, QueueTag(queue));
                try
                {
                    var failureClass = error is MessageHandlingException classified ? classified.Failure : FailureClass.TransientDependency;
                    var reason = error is MessageHandlingException classifiedError ? classifiedError.Reason : null;
                    var failedAt = DateTimeOffset.UtcNow;
                    var firstFailure = failedAt;
                    if (delivery.BasicProperties.Headers?.TryGetValue("rh-first-failure", out var firstValue) == true)
                    {
                        var text = firstValue is byte[] bytes ? Encoding.UTF8.GetString(bytes) : firstValue as string;
                        if (DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var parsed) && parsed <= failedAt) firstFailure = parsed;
                    }
                    var metadata = new FailureMetadata(delivery.BasicProperties.MessageId ?? message?.MessageId.ToString("D")
                        ?? Convert.ToHexString(SHA256.HashData(body)), message?.MessageType ?? delivery.BasicProperties.Type ?? "Malformed",
                        message?.SchemaVersion ?? 0, message?.CorrelationId ?? delivery.BasicProperties.CorrelationId ?? "unavailable",
                        FailureRouter.Attempt(delivery.BasicProperties), failureClass, firstFailure, failedAt,
                        reason);
                    var action = await failures.TransferAsync(queue, body, delivery.BasicProperties, metadata, stopping.Token);
                    outcome = action.ToString().ToLowerInvariant();
                    await channel.BasicAckAsync(delivery.DeliveryTag, false, stopping.Token);
                }
                catch (Exception transferError)
                {
                    outcome = "transfer_failed";
                    completion.TrySetException(transferError);
                    stopping.Cancel();
                }
            }
            finally
            {
                MessagingMetrics.RecordConsumerLatency(queue, outcome, Stopwatch.GetElapsedTime(started));
            }
        };
        // Consumer shutdown callbacks share the delivery dispatcher and can sit
        // behind a blocked handler. Channel shutdown must cancel it directly.
        Task OnChannelShutdown(object sender, ShutdownEventArgs reason)
        {
            completion.TrySetException(new IOException("Consumer transport closed."));
            stopping.Cancel();
            return Task.CompletedTask;
        }
        channel.ChannelShutdownAsync += OnChannelShutdown;
        try
        {
            await channel.BasicConsumeAsync(queue, autoAck: false, consumer: consumer, cancellationToken: cancellationToken);
            onSubscribed?.Invoke();
            await completion.Task.WaitAsync(cancellationToken);
        }
        finally
        {
            channel.ChannelShutdownAsync -= OnChannelShutdown;
            stopping.Cancel();
        }
    }

    private static KeyValuePair<string, object?> QueueTag(string queue) =>
        new("messaging.destination.name", queue);
}
