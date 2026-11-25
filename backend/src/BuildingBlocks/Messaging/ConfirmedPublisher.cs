using System.Diagnostics;
using System.Text.Json;
using RabbitMQ.Client;
using RabbitMQ.Client.Exceptions;

namespace RideHailing.Messaging;

public enum PublishOutcome { Confirmed, Nacked, Unroutable, Unknown }
public static class MessagingTrace
{
    public static readonly ActivitySource Source = new("RideHailing.Messaging", "1.0.0");
}

public sealed class ConfirmedPublisher : IAsyncDisposable
{
    private readonly IChannel _channel;
    public bool IsOpen => _channel.IsOpen;
    private readonly SemaphoreSlim _gate = new(1);
    private readonly FaultPointProvider? faults;
    private ConfirmedPublisher(IChannel channel, FaultPointProvider? faults) { _channel = channel; this.faults = faults; }
    public static async Task<ConfirmedPublisher> CreateAsync(IConnection connection, CancellationToken cancellationToken = default, FaultPointProvider? faults = null) =>
        new(await connection.CreateChannelAsync(new CreateChannelOptions(true, true), cancellationToken), faults);

    public async Task<PublishOutcome> PublishAsync<T>(string exchange, string routingKey, MessageEnvelopeV1<T> message,
        CancellationToken cancellationToken = default)
    {
        message.Validate();
        var bytes = JsonSerializer.SerializeToUtf8Bytes(message, new JsonSerializerOptions(JsonSerializerDefaults.Web));
        await _gate.WaitAsync(cancellationToken);
        try
        {
            using var span = MessagingTrace.Source.StartActivity("messaging.publish", ActivityKind.Producer);
            span?.SetTag("messaging.system", "rabbitmq");
            span?.SetTag("messaging.destination.name", exchange);
            var properties = new BasicProperties { Persistent = true, ContentType = "application/json",
                MessageId = message.MessageId.ToString("D"), Type = message.MessageType, CorrelationId = message.CorrelationId,
                Headers = TraceContextHeaders.Capture().ToDictionary(x => x.Key, x => (object?)x.Value) };
            var started = Stopwatch.GetTimestamp();
            var outcome = PublishOutcome.Unknown;
            try
            {
                if (faults is not null) await faults.HitAsync(FaultPointProvider.BeforePublish, cancellationToken);
                await _channel.BasicPublishAsync(exchange, routingKey, mandatory: true, properties, bytes, cancellationToken);
                outcome = PublishOutcome.Confirmed;
                span?.SetTag("messaging.publish.outcome", "confirmed");
                return outcome;
            }
            catch (PublishException ex)
            {
                outcome = ex.IsReturn ? PublishOutcome.Unroutable : PublishOutcome.Nacked;
                span?.SetTag("messaging.publish.outcome", outcome.ToString());
                return outcome;
            }
            catch (Exception ex) when (ex is OperationCanceledException or IOException or RabbitMQClientException)
            {
                outcome = PublishOutcome.Unknown;
                span?.SetStatus(ActivityStatusCode.Error, "publish-outcome-unknown");
                return outcome;
            }
            finally { MessagingMetrics.RecordPublish(exchange, outcome, Stopwatch.GetElapsedTime(started)); }
        }
        finally { _gate.Release(); }
    }
    public async ValueTask DisposeAsync() { await _channel.DisposeAsync(); _gate.Dispose(); }
}
