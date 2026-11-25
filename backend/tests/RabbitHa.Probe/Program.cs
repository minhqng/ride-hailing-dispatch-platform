using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Configuration;
using RabbitMQ.Client;
using RideHailing.Messaging;

namespace RideHailing.RabbitHaProbe;

/// <summary>
/// Test-only probe for the disposable 3-node RabbitMQ profile. It exercises the
/// production publisher and manual-ACK consumer building blocks, but its file
/// based dedup store is probe-local: it is not a replacement for a service's
/// PostgreSQL processed-messages table.
/// </summary>
public static class Program
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { WriteIndented = true };

    public static async Task<int> Main(string[] args)
    {
        ProbeOptions options;
        try
        {
            options = ProbeOptions.Parse(args);
        }
        catch (ArgumentException error)
        {
            Console.Error.WriteLine(error.Message);
            return 2;
        }

        var settings = BuildSettings();
        var resultPath = options.ResultFile;
        try
        {
            return options.Command switch
            {
                "self-check" => await SelfCheckAsync(settings, resultPath),
                "topology" => await TopologyAsync(options, settings, resultPath),
                "publish-batch" => await PublishBatchAsync(options, settings, resultPath),
                "publish-loop" => await PublishLoopAsync(options, settings, resultPath),
                "consume-loop" => await ConsumeLoopAsync(options, settings, resultPath),
                _ => throw new ArgumentException(
                    "Unknown command. Use self-check, topology, publish-batch, publish-loop or consume-loop.")
            };
        }
        catch (OperationCanceledException) when (options.Duration > TimeSpan.Zero)
        {
            await WriteFailureAsync(resultPath, "timeout", "Probe timed out.");
            return 3;
        }
        catch (ArgumentException error)
        {
            await WriteFailureAsync(resultPath, "usage", error.Message);
            Console.Error.WriteLine("PROBE_USAGE_FAILED");
            return 2;
        }
        catch (Exception error) when (error is not ArgumentException)
        {
            await WriteFailureAsync(resultPath, error.GetType().Name, "Probe failed; see bounded error class only.");
            Console.Error.WriteLine($"PROBE_FAILED {error.GetType().Name}");
            return 3;
        }
    }

    private static RabbitBrokerSettings BuildSettings()
    {
        var password = Environment.GetEnvironmentVariable("RABBITMQ_PASSWORD")
            ?? throw new InvalidOperationException("RABBITMQ_PASSWORD is required.");
        var values = new Dictionary<string, string?>
        {
            ["Messaging:Username"] = Environment.GetEnvironmentVariable("RABBITMQ_USER") ?? "ride",
            ["Messaging:Password"] = password,
            ["Messaging:VirtualHost"] = Environment.GetEnvironmentVariable("RABBITMQ_HA_VHOST") ?? "/",
            ["Messaging:Port"] = Environment.GetEnvironmentVariable("RABBITMQ_HA_PORT") ?? "5672",
            ["Messaging:Tls"] = Environment.GetEnvironmentVariable("RABBITMQ_HA_TLS") ?? "false"
        };
        var hosts = Environment.GetEnvironmentVariable("RABBITMQ_HA_HOSTS");
        if (!string.IsNullOrWhiteSpace(hosts))
            values["Messaging:Hosts"] = hosts;
        else
            values["Messaging:Host"] = Environment.GetEnvironmentVariable("RABBITMQ_HA_HOST") ?? "127.0.0.1";

        var configuration = new ConfigurationBuilder().AddInMemoryCollection(values).Build();
        return RabbitBrokerSettings.FromConfiguration(configuration, isDevelopment: true);
    }

    private static async Task<int> SelfCheckAsync(RabbitBrokerSettings settings, string? resultPath)
    {
        var productionRejected = false;
        try { _ = new FaultPointProvider("Production", enabled: true); }
        catch (InvalidOperationException) { productionRejected = true; }

        var disabledCannotArm = false;
        try { _ = new FaultPointProvider("Testing").Arm("self-check", TimeSpan.FromSeconds(1)); }
        catch (InvalidOperationException) { disabledCannotArm = true; }

        var critical = RabbitTopologyV1.Queues.Where(queue => queue.Critical).ToArray();
        var pass = settings.Endpoints.Count == 3 && productionRejected && disabledCannotArm && critical.Length > 0;
        await WriteAsync(resultPath, new
        {
            command = "self-check",
            status = pass ? "PASS" : "FAIL",
            broker = settings.ToString(),
            endpointCount = settings.Endpoints.Count,
            endpoints = settings.Endpoints,
            criticalQueues = critical.Select(queue => queue.Name).ToArray(),
            faultpointProductionRejected = productionRejected,
            faultpointDefaultCannotArm = disabledCannotArm,
            note = "No broker connection is used by self-check."
        });
        Console.WriteLine(pass ? "PROBE_SELF_CHECK_PASS" : "PROBE_SELF_CHECK_FAIL");
        return pass ? 0 : 4;
    }

    private static async Task<int> TopologyAsync(ProbeOptions options, RabbitBrokerSettings settings, string? resultPath)
    {
        using var timeout = options.Timeout();
        await using var connection = await ConnectAsync(settings, options, timeout.Token);
        await using var channel = await connection.CreateChannelAsync(cancellationToken: timeout.Token);
        await RabbitTopologyV1.DeclareAsync(channel, timeout.Token);
        var result = new
        {
            command = "topology",
            status = "PASS",
            broker = settings.ToString(),
            queues = RabbitTopologyV1.Queues.Select(queue => new
            {
                queue.Name,
                queue.Exchange,
                queue.RoutingKey,
                Type = queue.Critical ? "quorum" : "classic",
                queue.Critical
            }).ToArray()
        };
        await WriteAsync(resultPath, result);
        Console.WriteLine("PROBE_TOPOLOGY_OK");
        return 0;
    }

    private static async Task<int> PublishBatchAsync(ProbeOptions options, RabbitBrokerSettings settings, string? resultPath)
    {
        using var timeout = options.Timeout();
        await using var connection = await ConnectAsync(settings, options, timeout.Token);
        if (!options.NoDeclare)
        {
            await using var channel = await connection.CreateChannelAsync(cancellationToken: timeout.Token);
            await RabbitTopologyV1.DeclareAsync(channel, timeout.Token);
        }
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection, timeout.Token);
        var ids = new List<string>(options.Count);
        var outcomes = new Dictionary<string, int>(StringComparer.Ordinal);
        var started = DateTimeOffset.UtcNow;
        for (var i = 0; i < options.Count; i++)
        {
            var messageId = DeterministicGuid($"{options.Prefix}:{i}");
            ids.Add(messageId.ToString("D"));
            var message = Envelope(messageId, options.Prefix, i);
            var outcome = await publisher.PublishAsync(
                RabbitTopologyV1.CommandsExchange, "payment.authorize", message, timeout.Token);
            var name = outcome.ToString();
            outcomes[name] = outcomes.GetValueOrDefault(name) + 1;
            if (outcome != PublishOutcome.Confirmed)
            {
                await WriteAsync(resultPath, new
                {
                    command = "publish-batch",
                    status = "FAIL",
                    prefix = options.Prefix,
                    requested = options.Count,
                    published = ids.Count,
                    outcomes,
                    firstFailureIndex = i,
                    elapsedMilliseconds = (long)(DateTimeOffset.UtcNow - started).TotalMilliseconds
                });
                Console.Error.WriteLine($"PROBE_PUBLISH_FAILED {name}");
                return 4;
            }
        }

        await WriteAsync(resultPath, new
        {
            command = "publish-batch",
            status = "PASS",
            prefix = options.Prefix,
            requested = options.Count,
            published = ids.Count,
            messageIds = ids,
            outcomes,
            elapsedMilliseconds = (long)(DateTimeOffset.UtcNow - started).TotalMilliseconds
        });
        Console.WriteLine("PROBE_PUBLISH_BATCH_OK");
        return 0;
    }

    private static async Task<int> PublishLoopAsync(ProbeOptions options, RabbitBrokerSettings settings, string? resultPath)
    {
        using var stop = new CancellationTokenSource(options.Duration);
        var started = DateTimeOffset.UtcNow;
        var outcomes = new Dictionary<string, long>(StringComparer.Ordinal);
        long confirmed = 0, confirmedAfterLoss = 0, attempts = 0, reconnectAttempts = 0, reconnects = 0;
        DateTimeOffset? firstLoss = null;
        var ready = false;
        var lossArmed = false;
        var firstConnection = true;
        var topologyReady = false;
        IConnection? connection = null;
        ConfirmedPublisher? publisher = null;
        var sequence = 0;
        bool LossArmed() => lossArmed ||
            (!string.IsNullOrWhiteSpace(options.LossMarker) && File.Exists(options.LossMarker));
        async Task ResetAfterUnknownAsync()
        {
            var stalePublisher = publisher;
            var staleConnection = connection;
            publisher = null;
            connection = null;
            if (stalePublisher is not null)
            {
                try { await stalePublisher.DisposeAsync().AsTask().WaitAsync(TimeSpan.FromSeconds(2)); }
                catch { /* The dead broker must not block a probe reconnect. */ }
            }
            if (staleConnection is not null)
            {
                try { await staleConnection.DisposeAsync().AsTask().WaitAsync(TimeSpan.FromSeconds(2)); }
                catch { /* The process exit closes a stranded test connection. */ }
            }
        }

        try
        {
            while (!stop.IsCancellationRequested)
            {
                lossArmed = LossArmed();
                if (publisher is null || !publisher.IsOpen)
                {
                    // A previously opened channel being closed after the
                    // orchestrator armed the marker is an observed loss, not a
                    // prediction from the marker itself.
                    if (lossArmed && (publisher is not null || connection is not null))
                        firstLoss ??= DateTimeOffset.UtcNow;
                    await ResetAfterUnknownAsync();

                    reconnectAttempts++;
                    try
                    {
                        using var setup = CancellationTokenSource.CreateLinkedTokenSource(stop.Token);
                        setup.CancelAfter(TimeSpan.FromSeconds(20));
                        var useInitialEndpoint = firstConnection;
                        firstConnection = false;
                        connection = await ConnectAsync(settings, options, setup.Token, useInitialEndpoint);
                        if (!topologyReady)
                        {
                            await using (var channel = await connection.CreateChannelAsync(cancellationToken: setup.Token))
                                await RabbitTopologyV1.DeclareAsync(channel, setup.Token);
                            topologyReady = true;
                        }
                        publisher = await ConfirmedPublisher.CreateAsync(connection, setup.Token);
                        reconnectAttempts--; // Count only failed reconnect attempts.
                        if (!useInitialEndpoint) reconnects++;
                    }
                    catch (Exception error) when (error is not OperationCanceledException || !stop.IsCancellationRequested)
                    {
                        lossArmed = LossArmed();
                        if (lossArmed) firstLoss ??= DateTimeOffset.UtcNow;
                        Console.WriteLine($"PROBE_RECONNECT_FAILED {error.GetType().Name}");
                        await DelayAsync(TimeSpan.FromMilliseconds(250), stop.Token);
                        continue;
                    }
                }

                var messageId = DeterministicGuid($"{options.Prefix}:{sequence++}");
                attempts++;
                try
                {
                    var outcome = await publisher.PublishAsync(
                        RabbitTopologyV1.CommandsExchange, "payment.authorize",
                        Envelope(messageId, options.Prefix, sequence), stop.Token)
                        .WaitAsync(TimeSpan.FromSeconds(8), stop.Token);
                    var name = outcome.ToString();
                    outcomes[name] = outcomes.GetValueOrDefault(name) + 1;
                    if (outcome == PublishOutcome.Confirmed)
                    {
                        confirmed++;
                        if (firstLoss is not null) confirmedAfterLoss++;
                        if (!ready)
                        {
                            ready = true;
                            await WriteReadyAsync(options.ReadyFile);
                            Console.WriteLine("PROBE_PUBLISH_READY");
                        }
                    }
                    else if (outcome == PublishOutcome.Unknown)
                    {
                        lossArmed = LossArmed();
                        if (lossArmed) firstLoss ??= DateTimeOffset.UtcNow;
                        await ResetAfterUnknownAsync();
                    }
                }
                catch (Exception error) when (error is not OperationCanceledException || !stop.IsCancellationRequested)
                {
                    outcomes["Unknown"] = outcomes.GetValueOrDefault("Unknown") + 1;
                    lossArmed = LossArmed();
                    if (lossArmed) firstLoss ??= DateTimeOffset.UtcNow;
                    await ResetAfterUnknownAsync();
                }

                if (publisher is not null && !publisher.IsOpen)
                {
                    lossArmed = LossArmed();
                    if (lossArmed) firstLoss ??= DateTimeOffset.UtcNow;
                }
                await DelayAsync(TimeSpan.FromMilliseconds(150), stop.Token);
            }
        }
        catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
        finally
        {
            await ResetAfterUnknownAsync();
        }

        var result = new
        {
            command = "publish-loop",
            status = confirmed > 0 && firstLoss is not null && confirmedAfterLoss > 0 ? "PASS" : "FAIL",
            prefix = options.Prefix,
            durationSeconds = options.Duration.TotalSeconds,
            attempts,
            confirmed,
            confirmedAfterFirstLoss = confirmedAfterLoss,
            firstLossAtUtc = firstLoss,
            reconnectAttempts,
            reconnects,
            outcomes,
            startedAtUtc = started,
            finishedAtUtc = DateTimeOffset.UtcNow,
            elapsedMilliseconds = (long)(DateTimeOffset.UtcNow - started).TotalMilliseconds
        };
        await WriteAsync(resultPath, result);
        Console.WriteLine(result.status == "PASS" ? "PROBE_PUBLISH_LOOP_PASS" : "PROBE_PUBLISH_LOOP_FAIL");
        return result.status == "PASS" ? 0 : 4;
    }

    private static async Task<int> ConsumeLoopAsync(ProbeOptions options, RabbitBrokerSettings settings, string? resultPath)
    {
        using var stop = new CancellationTokenSource(options.Duration);
        _ = Task.Run(async () =>
        {
            if (string.IsNullOrWhiteSpace(options.StopFile)) return;
            while (!stop.IsCancellationRequested)
            {
                if (File.Exists(options.StopFile))
                {
                    stop.Cancel();
                    return;
                }
                try { await Task.Delay(200, stop.Token); }
                catch (OperationCanceledException) { return; }
            }
        }, stop.Token);

        var durableLog = options.DeliveryLog
            ?? throw new ArgumentException("consume-loop requires --delivery-log.");
        var seen = await LoadSeenAsync(durableLog, stop.Token);
        var gate = new SemaphoreSlim(1, 1);
        long deliveries = 0, unique = 0, duplicates = 0, subscriptions = 0;
        DateTimeOffset? firstDelivery = null, lastDelivery = null;
        var ready = false;
        var firstConnection = true;
        var topologyReady = options.NoDeclare;
        var started = DateTimeOffset.UtcNow;

        try
        {
            while (!stop.IsCancellationRequested)
            {
                IConnection? connection = null;
                try
                {
                    using var attempt = CancellationTokenSource.CreateLinkedTokenSource(stop.Token);
                    attempt.CancelAfter(TimeSpan.FromSeconds(30));
                    var subscribed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
                    var useInitialEndpoint = firstConnection;
                    firstConnection = false;
                    connection = await ConnectAsync(settings, options, attempt.Token, useInitialEndpoint);
                    if (!topologyReady && !options.NoDeclare)
                    {
                        await using (var channel = await connection.CreateChannelAsync(cancellationToken: attempt.Token))
                            await RabbitTopologyV1.DeclareAsync(channel, attempt.Token);
                    }
                    topologyReady = true;
                    var consumer = ManualAckConsumer.RunAsync<object>(connection, options.Queue, async (message, token) =>
                    {
                        var id = message.MessageId;
                        deliveries++;
                        firstDelivery ??= DateTimeOffset.UtcNow;
                        lastDelivery = DateTimeOffset.UtcNow;
                        var isNew = false;
                        await gate.WaitAsync(token);
                        try
                        {
                            if (seen.Add(id))
                            {
                                isNew = true;
                                unique++;
                                // The probe's durable marker is the file append. It
                                // must finish before the handler returns (and ACK).
                                await AppendDeliveryAsync(durableLog, id, message.MessageType, CancellationToken.None);
                            }
                            else
                            {
                                duplicates++;
                            }
                            if (isNew)
                                await WriteStatusAsync(options, deliveries, unique, duplicates,
                                    subscriptions, firstDelivery, lastDelivery, CancellationToken.None);
                        }
                        finally { gate.Release(); }
                    }, attempt.Token, onSubscribed: () =>
                    {
                        subscriptions++;
                        if (!ready)
                        {
                            ready = true;
                            WriteReady(options.ReadyFile);
                            Console.WriteLine("PROBE_CONSUMER_READY");
                        }
                        WriteStatus(options, deliveries, unique, duplicates, subscriptions, firstDelivery, lastDelivery);
                        subscribed.TrySetResult();
                    }, declareTopology: false);
                    var first = await Task.WhenAny(consumer, subscribed.Task);
                    if (first == subscribed.Task)
                    {
                        // Subscription succeeded; keep the same linked token but
                        // disable the setup deadline so normal consumption is not
                        // interrupted after 15 seconds.
                        attempt.CancelAfter(Timeout.InfiniteTimeSpan);
                    }
                    await consumer;
                }
                catch (OperationCanceledException) when (stop.IsCancellationRequested) { break; }
                catch (Exception error) when (error is not OperationCanceledException || !stop.IsCancellationRequested)
                {
                    Console.WriteLine($"PROBE_CONSUMER_RECONNECT {error.GetType().Name}: {error.Message}");
                    await WriteStatusAsync(options, deliveries, unique, duplicates, subscriptions, firstDelivery, lastDelivery, stop.Token);
                }
                finally
                {
                    if (connection is not null)
                    {
                        try { await connection.DisposeAsync().AsTask().WaitAsync(TimeSpan.FromSeconds(2)); }
                        catch { /* Process exit closes a stranded test connection. */ }
                    }
                }

                await DelayAsync(TimeSpan.FromMilliseconds(250), stop.Token);
            }
        }
        catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
        finally
        {
            var reconnects = Math.Max(0, subscriptions - 1);
            await WriteAsync(resultPath, new
            {
                command = "consume-loop",
                status = unique > 0 ? "PASS" : "FAIL",
                queue = options.Queue,
                deliveries,
                unique,
                duplicates,
                subscriptions,
                reconnects,
                firstDeliveryAtUtc = firstDelivery,
                lastDeliveryAtUtc = lastDelivery,
                startedAtUtc = started,
                finishedAtUtc = DateTimeOffset.UtcNow,
                durableLog
            });
            Console.WriteLine("PROBE_CONSUMER_STOPPED");
        }

        return 0;
    }

    private static async Task<IConnection> ConnectAsync(RabbitBrokerSettings settings, ProbeOptions options,
        CancellationToken ct, bool useInitialEndpoint = true)
    {
        if (useInitialEndpoint && !string.IsNullOrWhiteSpace(options.InitialHost))
            return await ConnectEndpointAsync(settings, options.InitialHost, options.InitialPort, options.ClientName, ct);

        // Try the configured endpoints in sequence. RabbitMQ.Client's
        // multi-endpoint resolver can keep waiting on the killed endpoint
        // instead of moving to a healthy survivor, which made the loss window
        // unobservable. This is a probe-local bounded host loop; it does not
        // claim that every application service reconnects identically.
        Exception? last = null;
        foreach (var endpoint in settings.Endpoints)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                return await ConnectEndpointAsync(settings, endpoint.Host, endpoint.Port, options.ClientName, ct);
            }
            catch (Exception error) when (error is not OperationCanceledException || !ct.IsCancellationRequested)
            {
                last = error;
            }
        }
        throw new InvalidOperationException(
            $"No broker endpoint accepted a connection; attempted {settings.Endpoints.Count}.", last);
    }

    private static async Task<IConnection> ConnectEndpointAsync(RabbitBrokerSettings settings,
        string host, int port, string clientName, CancellationToken ct)
    {
        var factory = settings.CreateFactory(new BrokerEndpoint(host, port));
        // Probe-only bounds: a killed endpoint must not consume the whole
        // probe window. The shared settings keep the client defaults.
        factory.RequestedConnectionTimeout = TimeSpan.FromSeconds(3);
        using var attempt = CancellationTokenSource.CreateLinkedTokenSource(ct);
        attempt.CancelAfter(TimeSpan.FromSeconds(5));
        return await factory.CreateConnectionAsync(clientName, attempt.Token)
            .WaitAsync(TimeSpan.FromSeconds(8), ct);
    }

    private static MessageEnvelopeV1<object> Envelope(Guid messageId, string prefix, int sequence) => new(
        messageId,
        "HaProbe",
        MessageEnvelopeV1<object>.CurrentSchemaVersion,
        DateTimeOffset.UtcNow,
        prefix,
        null,
        prefix,
        sequence,
        new { probe = "w14-ha", sequence });

    private static Guid DeterministicGuid(string value)
    {
        var hash = SHA256.HashData(Encoding.UTF8.GetBytes(value));
        return new Guid(hash.AsSpan(0, 16));
    }

    private static async Task<HashSet<Guid>> LoadSeenAsync(string path, CancellationToken ct)
    {
        var seen = new HashSet<Guid>();
        if (!File.Exists(path)) return seen;
        foreach (var line in await File.ReadAllLinesAsync(path, ct))
        {
            if (string.IsNullOrWhiteSpace(line)) continue;
            try
            {
                using var document = JsonDocument.Parse(line);
                if (document.RootElement.TryGetProperty("messageId", out var property) &&
                    Guid.TryParse(property.GetString(), out var id))
                    seen.Add(id);
            }
            catch (JsonException)
            {
                // A process crash may leave one partial append; it is not a
                // completed marker, so it must not be treated as processed.
            }
        }
        return seen;
    }

    private static async Task AppendDeliveryAsync(string path, Guid messageId, string? messageType, CancellationToken ct)
    {
        var directory = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrWhiteSpace(directory)) Directory.CreateDirectory(directory);
        var line = JsonSerializer.Serialize(new
        {
            messageId = messageId.ToString("D"),
            messageType = string.IsNullOrWhiteSpace(messageType) ? "unknown" : messageType,
            receivedAt = DateTimeOffset.UtcNow
        }) + Environment.NewLine;
        await File.AppendAllTextAsync(path, line, ct);
    }

    private static void WriteReady(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        var directory = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrWhiteSpace(directory)) Directory.CreateDirectory(directory);
        File.WriteAllText(path, DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture));
    }

    private static async Task WriteReadyAsync(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        var directory = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrWhiteSpace(directory)) Directory.CreateDirectory(directory);
        await File.WriteAllTextAsync(path, DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture));
    }

    private static async Task WriteStatusAsync(ProbeOptions options, long deliveries, long unique,
        long duplicates, long subscriptions, DateTimeOffset? first, DateTimeOffset? last, CancellationToken ct) =>
        await WriteStatusCoreAsync(options.StatusFile, deliveries, unique, duplicates, subscriptions, first, last, ct);

    private static void WriteStatus(ProbeOptions options, long deliveries, long unique,
        long duplicates, long subscriptions, DateTimeOffset? first, DateTimeOffset? last) =>
        WriteStatusCoreAsync(options.StatusFile, deliveries, unique, duplicates, subscriptions, first, last, default)
            .GetAwaiter().GetResult();

    private static async Task WriteStatusCoreAsync(string? path, long deliveries, long unique,
        long duplicates, long subscriptions, DateTimeOffset? first, DateTimeOffset? last, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        var directory = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrWhiteSpace(directory)) Directory.CreateDirectory(directory);
        // Handler callbacks may overlap with the subscription callback. A
        // unique temporary name prevents two atomic status updates colliding.
        var body = JsonSerializer.Serialize(new
        {
            deliveries,
            unique,
            duplicates,
            subscriptions,
            reconnects = Math.Max(0, subscriptions - 1),
            firstDeliveryAtUtc = first,
            lastDeliveryAtUtc = last,
            observedAtUtc = DateTimeOffset.UtcNow
        }, Json);
        var temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        await File.WriteAllTextAsync(temporary, body, ct);
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                File.Move(temporary, path, overwrite: true);
                break;
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                // A local OneDrive/AV scanner may briefly hold the destination.
                if (attempt >= 4)
                {
                    await File.WriteAllTextAsync(path, body, ct);
                    try { File.Delete(temporary); } catch (IOException) { }
                    break;
                }
                await Task.Delay(50, ct);
            }
        }
    }

    private static async Task DelayAsync(TimeSpan delay, CancellationToken ct)
    {
        try { await Task.Delay(delay, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
    }

    private static async Task WriteAsync(string? path, object value)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        var directory = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrWhiteSpace(directory)) Directory.CreateDirectory(directory);
        await File.WriteAllTextAsync(path, JsonSerializer.Serialize(value, Json));
    }

    private static async Task WriteFailureAsync(string? path, string errorClass, string message)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        await WriteAsync(path, new
        {
            status = "FAIL",
            errorClass,
            message,
            finishedAtUtc = DateTimeOffset.UtcNow
        });
    }
}

internal sealed record ProbeOptions(
    string Command, TimeSpan Duration, string? ReadyFile, string? ResultFile, string? StopFile,
    string? StatusFile, string? DeliveryLog, string? LossMarker, string? InitialHost, int InitialPort,
    string Queue, int Count, string Prefix, string ClientName, bool NoDeclare)
{
    public CancellationTokenSource Timeout() => new(Duration > TimeSpan.Zero ? Duration : TimeSpan.FromSeconds(30));

    public static ProbeOptions Parse(string[] args)
    {
        if (args.Length == 0) throw new ArgumentException("A command is required.");
        var command = args[0];
        string? Read(string name)
        {
            for (var i = 1; i < args.Length - 1; i++)
                if (args[i] == name) return args[i + 1];
            return null;
        }
        int Int(string name, int fallback) =>
            int.TryParse(Read(name), NumberStyles.Integer, CultureInfo.InvariantCulture, out var value) ? value : fallback;
        var duration = Int("--duration-seconds", 30);
        if (duration is < 1 or > 900) throw new ArgumentException("--duration-seconds must be 1..900.");
        var count = Int("--count", 10);
        if (count is < 1 or > 10000) throw new ArgumentException("--count must be 1..10000.");
        var initialPort = Int("--initial-port", 5672);
        if (initialPort is < 1 or > 65535) throw new ArgumentException("--initial-port must be a TCP port.");
        var commandName = command.Trim().ToLowerInvariant();
        return new(
            commandName,
            TimeSpan.FromSeconds(duration),
            Read("--ready-file"),
            Read("--result-file"),
            Read("--stop-file"),
            Read("--status-file"),
            Read("--delivery-log"),
            Read("--loss-marker"),
            Read("--initial-host"),
            initialPort,
            Read("--queue") ?? "payment.commands.v1",
            count,
            Read("--prefix") ?? "w14-ha-probe",
            Read("--client-name") ?? $"w14-ha-{commandName}-{Environment.ProcessId}",
            // Publish batches are probe messages against topology that the
            // explicit `topology` command already declared. Re-declaring after
            // a broker-node loss can block on quorum leader election; never do
            // it on this path. `--no-declare` remains accepted for clarity.
            args.Contains("--no-declare", StringComparer.Ordinal) || commandName == "publish-batch");
    }
}
