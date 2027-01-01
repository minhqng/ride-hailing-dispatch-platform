using System.Text.Json;
using RabbitMQ.Client;
using RabbitMQ.Client.Exceptions;
using RideHailing.Messaging;

namespace DriverMatchingRelay;

public interface IIsolatedRelayPublisher : IAsyncDisposable
{
    Task<PublishOutcome> PublishAsync(MessageEnvelopeV1<JsonElement> message, CancellationToken ct);
}

/// <summary>Serialized relay transport; no topology declarations or default credentials.</summary>
public sealed class IsolatedRelayPublisher : IIsolatedRelayPublisher
{
    private readonly IsolatedRelayOptions options;
    private readonly HashSet<string> approved;
    private readonly IsolatedRelayHealth? health;
    private readonly SemaphoreSlim gate = new(1);
    private readonly object lifetime = new();
    private readonly CancellationTokenSource stopping = new();
    private Task? disposal;
    private Task retirement = Task.CompletedTask;
    private IConnection? connection;
    private ConfirmedPublisher? publisher;
    private DateTimeOffset retryAfter;
    private string status = "idle";
    public string Status
    {
        get => Volatile.Read(ref status);
        private set { Volatile.Write(ref status, value); if (health is not null) health.Status = value; }
    }
    public Task Retirement => Volatile.Read(ref retirement);
    public Task? Disposal { get { lock (lifetime) return disposal; } }

    public IsolatedRelayPublisher(IsolatedRelayOptions options, IsolatedRelayHealth? health = null)
    {
        options.Validate(IsolatedRelayOptions.EnvironmentName, new HashSet<string>(StringComparer.Ordinal)
        { "DriverAvailable", "DriverOffline", "DriverReserved", "DriverReservationReleased", "MatchingFailed" });
        if (!options.Enabled) throw new InvalidOperationException("Isolated publisher is disabled.");
        this.options = options;
        this.health = health;
        approved = new(options.ApprovedEvents, StringComparer.Ordinal);
    }

    public async Task<PublishOutcome> PublishAsync(MessageEnvelopeV1<JsonElement> message, CancellationToken ct)
    {
        if (!approved.Contains(message.MessageType)) throw new InvalidOperationException("Event has no approved isolated destination.");
        CancellationTokenSource deadline;
        lock (lifetime)
        {
            ObjectDisposedException.ThrowIf(disposal is not null, this);
            deadline = CancellationTokenSource.CreateLinkedTokenSource(ct, stopping.Token);
        }
        using var attempt = deadline;
        await gate.WaitAsync(deadline.Token);
        try
        {
            deadline.Token.ThrowIfCancellationRequested();
            if (DateTimeOffset.UtcNow < retryAfter)
                throw new InvalidOperationException("Relay recovery delay has not elapsed.");
            deadline.CancelAfter(TimeSpan.FromSeconds(options.PublishSeconds));
            PublishOutcome outcome;
            try
            {
                if (publisher is null)
                {
                    var factory = new ConnectionFactory
                    {
                        HostName = options.Host, Port = options.Port, VirtualHost = options.VirtualHost,
                        UserName = options.UserName, Password = options.Password,
                        AutomaticRecoveryEnabled = false, TopologyRecoveryEnabled = false,
                        RequestedConnectionTimeout = TimeSpan.FromSeconds(options.PublishSeconds),
                        ContinuationTimeout = TimeSpan.FromSeconds(options.PublishSeconds)
                    };
                    connection = await factory.CreateConnectionAsync(deadline.Token);
                    publisher = await ConfirmedPublisher.CreateAsync(connection, deadline.Token);
                }
                outcome = await publisher.PublishAsync(options.Exchange, options.RoutingKey, message, deadline.Token);
            }
            catch (Exception ex) when (ex is IOException or RabbitMQClientException or OperationCanceledException or TimeoutException)
            {
                outcome = PublishOutcome.Unknown;
            }
            Status = outcome.ToString();
            // Cleanup exceptions must escape; they are never converted to a publish result.
            if (outcome != PublishOutcome.Confirmed) await AbandonAsync(outcome.ToString());
            return outcome;
        }
        finally { gate.Release(); }
    }

    private async Task AbandonAsync(string status)
    {
        Status = status;
        retryAfter = DateTimeOffset.UtcNow.AddSeconds(options.RetrySeconds);
        // One owner holds the gate until ALL client operations finish, including an overrun.
        var oldConnection = connection;
        var oldPublisher = publisher;
        connection = null;
        publisher = null;
        if (oldConnection is null && oldPublisher is null) return;
        Status = "retiring";
        var owned = RetireAsync();
        Volatile.Write(ref retirement, owned);
        try { await owned.WaitAsync(TimeSpan.FromSeconds(options.CleanupSeconds)); }
        catch (TimeoutException)
        {
            Status = "cleanup-overdue";
            // WaitAsync bounds observation only. Keep owning/awaiting the actual task;
            // neither disposal nor a replacement transport may overtake it.
            await owned;
            throw new TimeoutException("Isolated relay transport exceeded its cleanup budget.");
        }
        catch { Status = "cleanup-failed"; throw; }
        Status = status;
        retryAfter = DateTimeOffset.UtcNow.AddSeconds(options.RetrySeconds);

        async Task RetireAsync()
        {
            List<Exception> errors = [];
            if (oldConnection is not null)
                try { await oldConnection.AbortAsync(timeout: TimeSpan.FromSeconds(5)); }
                catch (Exception ex) { errors.Add(ex); }
            if (oldPublisher is not null)
                try { await oldPublisher.DisposeAsync(); }
                catch (Exception ex) { errors.Add(ex); }
            if (oldConnection is not null)
                try { await oldConnection.DisposeAsync(); }
                catch (Exception ex) { errors.Add(ex); }
            if (errors.Count != 0) throw new AggregateException("Isolated relay retirement failed.", errors);
        }
    }

    public ValueTask DisposeAsync()
    {
        lock (lifetime)
        {
            if (disposal is null)
            {
                stopping.Cancel();
                disposal = DrainAsync();
            }
            return new(disposal);
        }
    }

    private async Task DrainAsync()
    {
        await gate.WaitAsync();
        try { await AbandonAsync("stopped"); }
        finally { gate.Release(); }
    }
}
